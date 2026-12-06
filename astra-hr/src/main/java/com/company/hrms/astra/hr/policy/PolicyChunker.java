package com.company.hrms.astra.hr.policy;

import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.search.es7.PolicyChunk;
import com.company.hrms.astra.search.es7.PolicyDocument;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** 对受控制度 Markdown 按标题和段落切块。无共享状态，输入相同时切块标识稳定。 */
public final class PolicyChunker {
    public static final int MAX_CHUNK_CHARACTERS = 720;
    private static final int MAX_HEADING_LEVEL = 6;
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})[ \\t]+(.+?)\\s*$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");
    private static final String SENTENCE_ENDS = "。！？；.!?;";

    public List<PolicyChunk> split(PolicyDocument document, String markdown) {
        SpiChecks.text(markdown, "policy.rawContent");
        var chunks = new ArrayList<PolicyChunk>();
        var section = new StringBuilder();
        var headings = new String[MAX_HEADING_LEVEL];
        String fence = null;
        for (String line : markdown.lines().toList()) {
            var marker = FENCE.matcher(line);
            if (marker.matches()) {
                if (fence == null) {
                    fence = marker.group(1);
                } else if (marker.group(1).startsWith(fence) && marker.group(2).isBlank()) {
                    fence = null;
                }
                section.append(line).append('\n');
                continue;
            }
            var heading = HEADING.matcher(line);
            if (fence == null && heading.matches()) {
                append(document, path(headings, document), section, chunks);
                section.setLength(0);
                int level = heading.group(1).length() - 1;
                headings[level] = heading.group(2).replaceFirst("[ \\t]+#+$", "").strip();
                Arrays.fill(headings, level + 1, headings.length, null);
                continue;
            }
            section.append(line).append('\n');
        }
        append(document, path(headings, document), section, chunks);
        SpiChecks.require(!chunks.isEmpty(), "policy.chunks");
        return List.copyOf(chunks);
    }

    private static String path(String[] headings, PolicyDocument document) {
        var present = Arrays.stream(headings).filter(Objects::nonNull).filter(heading -> !heading.isBlank()).toList();
        return present.isEmpty() ? document.title() : String.join(" / ", present);
    }

    private static void append(PolicyDocument document, String path, StringBuilder section, List<PolicyChunk> chunks) {
        String remaining = section.toString().strip();
        while (!remaining.isEmpty()) {
            int length = remaining.codePointCount(0, remaining.length());
            int cut = length <= MAX_CHUNK_CHARACTERS ? remaining.length() : boundary(remaining);
            var key = JsonNodeFactory.instance.arrayNode().add(document.docId()).add(document.version())
                    .add(path).add(chunks.size());
            String chunkId = Sha256.hex(JcsCanonicalizer.canonicalize(key));
            chunks.add(new PolicyChunk(chunkId, document, path, remaining.substring(0, cut).strip()));
            remaining = remaining.substring(cut).strip();
        }
    }

    private static int boundary(String text) {
        int end = text.offsetByCodePoints(0, MAX_CHUNK_CHARACTERS);
        int minimum = text.offsetByCodePoints(0, MAX_CHUNK_CHARACTERS / 2);
        int paragraphEnd = text.lastIndexOf("\n\n", end - 2);
        if (paragraphEnd >= minimum) {
            return paragraphEnd + 2;
        }
        for (int index = end - 1; index >= minimum; index--) {
            if (SENTENCE_ENDS.indexOf(text.charAt(index)) >= 0) {
                return index + 1;
            }
        }
        return end;
    }
}
