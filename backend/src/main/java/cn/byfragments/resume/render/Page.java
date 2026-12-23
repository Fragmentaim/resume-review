package cn.byfragments.resume.render;

import com.fasterxml.jackson.annotation.JsonProperty;

public record Page(@JsonProperty("No") int no, @JsonProperty("Width") int width, @JsonProperty("Height") int height) {}
