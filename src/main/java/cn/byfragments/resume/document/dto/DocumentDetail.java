package cn.byfragments.resume.document.dto;

import cn.byfragments.resume.document.entity.Document;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.util.List;

public record DocumentDetail(@JsonUnwrapped Document document, List<SavedVersion> versions) {}
