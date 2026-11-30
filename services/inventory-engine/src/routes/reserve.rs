use axum::{extract::State, http::StatusCode, Json};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::{
    redis_store::ReserveResult,
    AppState,
};

#[derive(Debug, Deserialize)]
pub struct ReserveRequest {
    #[serde(rename = "orderId")]
    pub order_id: Uuid,
    pub lines: Vec<ReserveLine>,
}

#[derive(Debug, Deserialize)]
pub struct ReserveLine {
    #[serde(rename = "productId")]
    pub product_id: Uuid,
    pub quantity: i64,
}

#[derive(Debug, Serialize)]
pub struct ReserveResponse {
    #[serde(rename = "orderId")]
    pub order_id: Uuid,
}

pub async fn handler(
    State(state): State<AppState>,
    Json(body): Json<ReserveRequest>,
) -> Result<(StatusCode, Json<ReserveResponse>), (StatusCode, Json<serde_json::Value>)> {
    if body.lines.is_empty() || body.lines.iter().any(|line| line.quantity < 1) {
        return Err((
            StatusCode::BAD_REQUEST,
            Json(serde_json::json!({"error": "quantity must be >= 1"})),
        ));
    }

    match state
        .store
        .reserve(
            &body.order_id,
            &body.lines.iter().map(|line| (line.product_id, line.quantity)).collect::<Vec<_>>(),
        )
        .await
    {
        Ok(ReserveResult::Ok) => Ok((
            StatusCode::OK,
            Json(ReserveResponse {
                order_id: body.order_id,
            }),
        )),
        Ok(ReserveResult::InsufficientStock) => Err((
            StatusCode::CONFLICT,
            Json(serde_json::json!({"error": "insufficient_stock"})),
        )),
        Ok(ReserveResult::ProductNotFound) => Err((
            StatusCode::NOT_FOUND,
            Json(serde_json::json!({"error": "product_not_found"})),
        )),
        Err(e) => {
            tracing::error!("reserve error: {e:#}");
            Err((
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(serde_json::json!({"error": "internal_error"})),
            ))
        }
    }
}
