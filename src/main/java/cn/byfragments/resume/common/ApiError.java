package cn.byfragments.resume.common;

public final class ApiError extends RuntimeException {
    public final int status;
    public final String code;

    public ApiError(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ApiError conflict(String message) { return new ApiError(409, "conflict", message); }
    public static ApiError notFound() { return new ApiError(404, "not_found", "找不到该记录"); }
}
