package cn.byfragments.resume.document.dto;

public sealed interface UploadResult permits DocumentSummary, SavedVersion {
    String uploadedVersionId();
}
