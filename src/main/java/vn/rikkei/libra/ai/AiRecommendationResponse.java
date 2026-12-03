package vn.rikkei.libra.ai;

import java.util.List;

/** Kết quả gợi ý sách trả về cho bạn đọc. */
public record AiRecommendationResponse(
        String query,
        List<RecommendedBookItem> items,
        String model) {

    public record RecommendedBookItem(
            Long bookId,
            String title,
            String author,
            String reason) {
    }
}
