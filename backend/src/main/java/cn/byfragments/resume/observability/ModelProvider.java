package cn.byfragments.resume.observability;

import org.springframework.http.client.ClientHttpResponse;

interface ModelProvider {
    ClientHttpResponse send(String path, byte[] body);
}
