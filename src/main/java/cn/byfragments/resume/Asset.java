package cn.byfragments.resume;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

record Asset(@JsonProperty("ID") String id, @JsonProperty("OriginalName") String originalName,
             @JsonProperty("Pages") List<Page> pages) {}
