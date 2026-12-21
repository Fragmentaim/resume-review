package cn.byfragments.resume;

import com.fasterxml.jackson.annotation.JsonProperty;

record Page(@JsonProperty("No") int no, @JsonProperty("Width") int width, @JsonProperty("Height") int height) {}
