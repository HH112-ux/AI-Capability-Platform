package io.github.hh112ux.platform.knowledge.ingest;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import io.github.hh112ux.platform.common.ApiException;

final class ParserProtocol {
    private static final int MAGIC = 0x41495031;
    private static final int INVALID = -1, TOO_LARGE = -2, BUSY = -3, TIMEOUT = -4, FAILED = -5;

    private ParserProtocol() {}

    interface Handler {
        KnowledgeFileParser.Parsed parse(String name, byte[] bytes);
    }

    static void serve(InputStream in, OutputStream out, Handler handler) throws IOException {
        var input = new DataInputStream(in);
        if (input.readInt() != MAGIC) throw new IOException("Unknown parser protocol");
        String extension = input.readUTF();
        int length = input.readInt();
        if (length < 1 || length > KnowledgeFileParser.MAX_FILE_BYTES) throw new IOException("Invalid file length");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        var output = new DataOutputStream(out);
        output.writeInt(MAGIC);
        try {
            var parsed = handler.parse("upload." + extension, bytes);
            byte[] text = parsed.text().getBytes(StandardCharsets.UTF_8);
            output.writeInt(text.length);
            output.write(text);
        } catch (ApiException error) {
            output.writeInt(switch (error.code()) {
                case "INVALID_KNOWLEDGE_FILE" -> INVALID;
                case "KNOWLEDGE_FILE_TOO_LARGE" -> TOO_LARGE;
                case "PARSER_BUSY" -> BUSY;
                case "PARSER_TIMEOUT" -> TIMEOUT;
                default -> FAILED;
            });
        }
        output.flush();
    }

    static KnowledgeFileParser.Parsed exchange(String extension, byte[] bytes, InputStream in, OutputStream out)
            throws IOException {
        var output = new DataOutputStream(out);
        output.writeInt(MAGIC);
        output.writeUTF(extension);
        output.writeInt(bytes.length);
        output.write(bytes);
        output.flush();
        var input = new DataInputStream(in);
        if (input.readInt() != MAGIC) throw new IOException("Unexpected parser response");
        int length = input.readInt();
        if (length == INVALID) throw KnowledgeFileParser.invalid();
        if (length == TOO_LARGE) throw KnowledgeFileParser.tooLarge();
        if (length == BUSY) throw IsolatedFileParser.busy();
        if (length == TIMEOUT) throw IsolatedFileParser.timeout();
        if (length < 1 || length > 3 * KnowledgeFileParser.MAX_TEXT) throw new IOException("Invalid response length");
        var buffer = new byte[length];
        input.readFully(buffer);
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buffer)).toString();
        if (text.length() > KnowledgeFileParser.MAX_TEXT || text.isBlank() || text.indexOf(0) >= 0) {
            throw new IOException("Invalid parser text");
        }
        return new KnowledgeFileParser.Parsed(KnowledgeFileParser.mediaType(extension), text);
    }
}
