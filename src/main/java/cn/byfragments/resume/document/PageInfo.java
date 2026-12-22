package cn.byfragments.resume.document;

import com.fasterxml.jackson.annotation.JsonIgnore;

public record PageInfo(@JsonIgnore String versionId, int pageNo, int width, int height, String ocrStatus) {}
