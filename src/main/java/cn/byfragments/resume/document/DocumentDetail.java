package cn.byfragments.resume.document;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.util.List;

public record DocumentDetail(@JsonUnwrapped DocumentSummary document, List<SavedVersion> versions) {}
