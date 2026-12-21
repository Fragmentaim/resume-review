package cn.byfragments.resume;

final class ApiError extends RuntimeException {
    final int status;
    final String code;

    ApiError(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static ApiError conflict(String message) { return new ApiError(409, "conflict", message); }
    static ApiError notFound() { return new ApiError(404, "not_found", "找不到该记录"); }
}
