package cn.byfragments.resume.document;

public sealed interface UploadResult permits DocumentSummary, SavedVersion {
    String uploadedVersionId();
}
