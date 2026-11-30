use anyhow::{bail, Result};
use redis::{aio::ConnectionManager, AsyncCommands, Script};
use uuid::Uuid;

// Lua: atomic check-and-reserve
// KEYS[1..N] = stock:{productId}, KEYS[N+1] = hold:{orderId}
// ARGV[1] = number of lines, then product-id/quantity pairs, then ttl seconds.
// Returns: 1 ok, 0 already reserved, -1 insufficient stock, -2 product not found.
const RESERVE_SCRIPT: &str = r#"
local n = tonumber(ARGV[1])
local hold = KEYS[n + 1]
if redis.call('EXISTS', hold) == 1 then return 0 end
for i = 1, n do
  local stock = tonumber(redis.call('GET', KEYS[i]))
  if stock == nil then return -2 end
  local qty = tonumber(ARGV[1 + (i * 2)])
  if stock < qty then return -1 end
end
for i = 1, n do
  local product = ARGV[2 + ((i - 1) * 2)]
  local qty = tonumber(ARGV[3 + ((i - 1) * 2)])
  redis.call('DECRBY', KEYS[i], qty)
  redis.call('HSET', hold, product, qty)
end
redis.call('EXPIRE', hold, tonumber(ARGV[2 + (n * 2)]))
return 1
"#;

// Lua: atomic finalize (remove hold, stock already decremented)
// KEYS[1] = hold:{orderId}
// Returns: 1 finalized, or 0 if hold not found.
const FINALIZE_SCRIPT: &str = r#"
if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
redis.call('DEL', KEYS[1])
return 1
"#;

// Lua: atomic release (restore stock, remove hold)
// KEYS[1] = hold:{orderId}; stock keys are derived from hash fields.
const RELEASE_SCRIPT: &str = r#"
if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
local entries = redis.call('HGETALL', KEYS[1])
for i = 1, #entries, 2 do
  local product = entries[i]
  local qty = entries[i + 1]
  redis.call('INCRBY', 'stock:' .. product, tonumber(qty))
end
redis.call('DEL', KEYS[1])
return 1
"#;

#[derive(Clone)]
pub struct RedisStore {
    conn: ConnectionManager,
    hold_ttl: u64,
}

impl RedisStore {
    pub async fn new(redis_url: &str, hold_ttl: u64) -> Result<Self> {
        let client = redis::Client::open(redis_url)?;
        let conn = ConnectionManager::new(client).await?;
        Ok(Self { conn, hold_ttl })
    }

    fn stock_key(product_id: &Uuid) -> String {
        format!("stock:{}", product_id)
    }

    fn hold_key(order_id: &Uuid) -> String {
        format!("hold:{}", order_id)
    }

    /// Seed stock for a product (called once at startup or by admin).
    /// Only sets if the key does not already exist (NX).
    pub async fn init_stock(&self, product_id: &Uuid, quantity: i64) -> Result<()> {
        let mut conn = self.conn.clone();
        let key = Self::stock_key(product_id);
        // SET key value NX - only if not exists
        let _: Option<String> = conn.set_options(
            &key,
            quantity,
            redis::SetOptions::default().conditional_set(redis::ExistenceCheck::NX),
        ).await?;
        Ok(())
    }

    /// Get current available stock.
    pub async fn get_stock(&self, product_id: &Uuid) -> Result<Option<i64>> {
        let mut conn = self.conn.clone();
        let val: Option<i64> = conn.get(Self::stock_key(product_id)).await?;
        Ok(val)
    }

    /// Atomically reserve stock. Returns the reservation_id on success.
    pub async fn reserve(&self, order_id: &Uuid, lines: &[(Uuid, i64)]) -> Result<ReserveResult> {
        let mut conn = self.conn.clone();
        let mut script = Script::new(RESERVE_SCRIPT);
        for (product_id, _) in lines {
            script.key(Self::stock_key(product_id));
        }
        script.key(Self::hold_key(order_id)).arg(lines.len());
        for (product_id, quantity) in lines {
            script.arg(product_id.to_string()).arg(*quantity);
        }
        script.arg(self.hold_ttl);
        let result: i64 = script
            .invoke_async(&mut conn)
            .await?;
        match result {
            1 | 0 => Ok(ReserveResult::Ok),
            -1 => Ok(ReserveResult::InsufficientStock),
            -2 => Ok(ReserveResult::ProductNotFound),
            _ => bail!("Unexpected Lua result: {}", result),
        }
    }

    pub async fn release(&self, order_id: &Uuid) -> Result<ReleaseResult> {
        let mut conn = self.conn.clone();
        let result: i64 = Script::new(RELEASE_SCRIPT)
            .key(Self::hold_key(order_id))
            .invoke_async(&mut conn)
            .await?;
        Ok(if result == 1 { ReleaseResult::Ok } else { ReleaseResult::NotFound })
    }

    /// Finalize a hold (order paid). Hold removed, stock stays decremented.
    pub async fn finalize(&self, order_id: &Uuid) -> Result<FinalizeResult> {
        let mut conn = self.conn.clone();
        let qty: i64 = Script::new(FINALIZE_SCRIPT)
            .key(Self::hold_key(order_id))
            .invoke_async(&mut conn)
            .await?;
        if qty == 0 {
            Ok(FinalizeResult::NotFound)
        } else {
            Ok(FinalizeResult::Ok { quantity: qty })
        }
    }

    /// SSE: get stock for a list of product IDs in one round trip.
    pub async fn get_stocks(&self, product_ids: &[Uuid]) -> Result<Vec<(Uuid, i64)>> {
        if product_ids.is_empty() {
            return Ok(vec![]);
        }
        let mut conn = self.conn.clone();
        let keys: Vec<String> = product_ids.iter().map(Self::stock_key).collect();
        let values: Vec<Option<i64>> = conn.mget(&keys).await?;
        Ok(product_ids
            .iter()
            .zip(values)
            .map(|(id, qty)| (*id, qty.unwrap_or(0)))
            .collect())
    }
}

#[derive(Debug)]
pub enum ReserveResult {
    Ok,
    InsufficientStock,
    ProductNotFound,
}

#[derive(Debug)]
pub enum FinalizeResult {
    Ok { quantity: i64 },
    NotFound,
}

#[derive(Debug)]
pub enum ReleaseResult {
    Ok,
    NotFound,
}
