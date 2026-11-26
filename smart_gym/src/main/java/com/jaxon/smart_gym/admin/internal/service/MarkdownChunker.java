package com.jaxon.smart_gym.admin.internal.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class MarkdownChunker {

    private static final Pattern HEADING = Pattern.compile("^#{1,2}\\h+(.+)$");

    public record Chunk(int chunkNo, String heading, String content) {
    }

    public List<Chunk> split(String markdown) {
        var chunks = new ArrayList<Chunk>();
        var body = new StringBuilder();
        String heading = "正文";

        for (String line : markdown.lines().toList()) {
            var match = HEADING.matcher(line);
            if (match.matches() && !match.group(1).isBlank()) {
                addChunk(chunks, heading, body);
                heading = match.group(1).strip();
                body.setLength(0);
            } else {
                body.append(line).append('\n');
            }
        }
        addChunk(chunks, heading, body);
        return List.copyOf(chunks);
    }

    private void addChunk(List<Chunk> chunks, String heading, StringBuilder body) {
        String text = body.toString().strip();
        if (!text.isEmpty()) {
            chunks.add(new Chunk(chunks.size(), heading, heading + "\n\n" + text));
        }
    }
}
