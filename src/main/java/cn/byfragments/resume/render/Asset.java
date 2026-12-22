package cn.byfragments.resume.render;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record Asset(@JsonProperty("ID") String id, @JsonProperty("OriginalName") String originalName,
             @JsonProperty("Pages") List<Page> pages) {}
