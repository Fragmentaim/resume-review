package cn.byfragments.resume.document.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.UUID;

public record PageInfo(@JsonIgnore UUID versionId, int pageNo, int width, int height, String ocrStatus) {}
