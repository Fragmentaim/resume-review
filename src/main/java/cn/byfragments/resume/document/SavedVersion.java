package cn.byfragments.resume.document;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.util.List;

public record SavedVersion(@JsonUnwrapped Version version, List<PageInfo> pages) implements UploadResult {
    @Override public String uploadedVersionId() { return version.id().toString(); }
}
