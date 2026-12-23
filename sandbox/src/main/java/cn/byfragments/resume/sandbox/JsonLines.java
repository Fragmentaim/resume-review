package cn.byfragments.resume.sandbox;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.*;
import java.nio.file.Path;

final class JsonLines {
    private final Path file;
    private long offset;

    JsonLines(Path file, long offset) {
        this.file = file;
        this.offset = offset;
    }

    interface Row {
        void handle(JsonNode row) throws IOException;
    }

    // Leave an incomplete record for the next filesystem event.
    void read(Row consumer) throws IOException {
        try (var stream = new FileInputStream(file.toFile())) {
            stream.getChannel().position(offset);
            var line = new ByteArrayOutputStream();
            byte[] bytes = new byte[16384];
            for (int count; (count = stream.read(bytes)) != -1; ) {
                int start = 0;
                for (int pos = 0; pos < count; pos++) {
                    if (bytes[pos] != '\n') continue;
                    line.write(bytes, start, pos - start);
                    consumer.handle(Cccc.JSON.readTree(line.toByteArray()));
                    offset += line.size() + 1;
                    start = pos + 1;
                    line.reset();
                }
                line.write(bytes, start, count - start);
            }
        }
    }
}
