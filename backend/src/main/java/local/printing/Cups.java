package local.printing;

import java.io.*;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Component
class Cups {
    final Application.Settings config;
    private final HttpClient client;
    private final URI endpoint;
    private final String printerUri;
    private final AtomicInteger sequence = new AtomicInteger();

    Cups(Application.Settings config) throws URISyntaxException {
        this.config = config;
        if (!config.tls() && !config.password().isEmpty())
            throw new IllegalArgumentException("设置 CUPS_PASSWORD 时必须启用 CUPS_TLS");
        if (!config.printer().matches("[A-Za-z0-9_.-]+"))
            throw new IllegalArgumentException("无效的 CUPS 队列名");
        String path = "/printers/" + config.printer();
        endpoint = new URI(config.tls() ? "https" : "http", null, config.host(), config.port(), path, null, null);
        printerUri = new URI(config.tls() ? "ipps" : "ipp", null, config.host(), config.port(), path, null, null).toASCIIString();
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(config.timeout()).build();
    }

    // IPP/1.1 operation attributes precede an optional streamed document.
    record Attr(int tag, String name, byte[] value) {
        Attr(int tag, String name, String value) { this(tag, name, value.getBytes(StandardCharsets.UTF_8)); }
        static Attr integer(String name, int value) {
            return new Attr(0x21, name, java.nio.ByteBuffer.allocate(4).putInt(value).array());
        }
        static List<Attr> requested(String... names) {
            List<Attr> attributes = new ArrayList<>();
            for (String name : names)
                attributes.add(new Attr(0x44, attributes.isEmpty() ? "requested-attributes" : "", name));
            return attributes;
        }
        void write(DataOutputStream out) throws IOException {
            byte[] key = name.getBytes(StandardCharsets.US_ASCII);
            out.writeByte(tag); out.writeShort(key.length); out.write(key);
            out.writeShort(value.length); out.write(value);
        }
    }

    List<Map<String,List<String>>> call(int operation, List<Attr> attributes, Path file, int resultGroup) {
        int id = sequence.incrementAndGet();
        try {
            var buffer = new ByteArrayOutputStream();
            var out = new DataOutputStream(buffer);
            out.writeShort(0x0101); out.writeShort(operation); out.writeInt(id); out.writeByte(1);
            new Attr(0x47, "attributes-charset", "utf-8").write(out);
            new Attr(0x48, "attributes-natural-language", "en").write(out);
            new Attr(0x45, "printer-uri", printerUri).write(out);
            new Attr(0x42, "requesting-user-name", config.user()).write(out);
            for (Attr attr : attributes) attr.write(out);
            out.writeByte(3);
            var body = HttpRequest.BodyPublishers.ofByteArray(buffer.toByteArray());
            if (file != null) body = HttpRequest.BodyPublishers.concat(body, HttpRequest.BodyPublishers.ofFile(file));
            var request = HttpRequest.newBuilder(endpoint).timeout(config.timeout()).header("Content-Type", "application/ipp");
            if (!config.password().isEmpty()) {
                byte[] auth = (config.user() + ":" + config.password()).getBytes(StandardCharsets.UTF_8);
                request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(auth));
            }
            var response = client.send(request.POST(body).build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200)
                throw new ResponseStatusException(BAD_GATEWAY, "CUPS 返回 HTTP " + response.statusCode());
            return decode(response.body(), id, resultGroup);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "CUPS 请求已中断");
        } catch (IOException e) {
            throw new ResponseStatusException(BAD_GATEWAY, "无法从 CUPS 获取有效响应");
        }
    }

    private static List<Map<String,List<String>>> decode(byte[] data, int id, int wanted) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(data));
        in.readUnsignedShort();
        int status = in.readUnsignedShort();
        if (in.readInt() != id) throw new IOException("IPP request ID mismatch");
        if (status >= 0x100)
            throw new ResponseStatusException(status == 0x406 || status == 0x404 ? CONFLICT : BAD_GATEWAY,
                "CUPS 拒绝操作（IPP 0x%04x）".formatted(status));
        List<Map<String,List<String>>> groups = new ArrayList<>();
        Map<String,List<String>> group = null;
        String name = "";
        for (int tag; (tag = in.readUnsignedByte()) != 3;) {
            if (tag < 0x10) {
                group = tag == wanted ? new LinkedHashMap<>() : null;
                if (group != null) groups.add(group);
                name = "";
                continue;
            }
            byte[] key = field(in);
            if (key.length > 0) name = new String(key, StandardCharsets.UTF_8);
            byte[] raw = field(in);
            if (group == null) continue;
            String value = switch (tag) {
                case 0x21, 0x23 -> Integer.toString(new DataInputStream(new ByteArrayInputStream(raw)).readInt());
                case 0x22 -> Boolean.toString(raw.length == 1 && raw[0] != 0);
                default -> new String(raw, StandardCharsets.UTF_8);
            };
            group.computeIfAbsent(name, unused -> new ArrayList<>()).add(value);
        }
        return groups;
    }

    private static byte[] field(DataInputStream in) throws IOException {
        byte[] bytes = new byte[in.readUnsignedShort()];
        in.readFully(bytes);
        return bytes;
    }
}
