package cn.byfragments.resume.observability;

import java.io.IOException;
import java.io.InputStream;

interface ModelProvider {
    record Response(int status, String contentType, InputStream body) {}

    Response send(String path, byte[] body) throws IOException, InterruptedException;
}
