package local.printing;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;
import static local.printing.Cups.Attr;

@RestController
@RequestMapping("/api")
class PrintApi {
    private final Cups cups;
    PrintApi(Cups cups) { this.cups = cups; }

    private static String first(Map<String,List<String>> attrs, String field, String fallback) {
        return attrs.getOrDefault(field, List.of(fallback)).get(0);
    }

    @GetMapping("/status")
    Map<String,Object> status() {
        var groups = cups.call(0x0b, Attr.requested("printer-state", "printer-state-reasons",
            "printer-state-message", "printer-is-accepting-jobs", "device-uri"), null, 4);
        if (groups.isEmpty()) throw new ResponseStatusException(BAD_GATEWAY, "CUPS 未返回打印机状态");
        var printer = groups.get(0);
        var reasons = printer.getOrDefault("printer-state-reasons", List.of());
        String message = first(printer, "printer-state-message", "");
        String state = first(printer, "printer-state", "");
        boolean accepting = first(printer, "printer-is-accepting-jobs", "false").equals("true");
        String code;
        if (reasons.stream().anyMatch(r -> r.startsWith("offline") || r.startsWith("printer-offline") || r.startsWith("shutdown") || r.startsWith("power-off"))
                || message.toLowerCase(Locale.ROOT).contains("printer is offline")) code = "offline";
        else if (reasons.stream().anyMatch(r -> r.endsWith("-error") || r.startsWith("media-jam") || r.startsWith("media-empty"))
                || !accepting || state.equals("5")) code = "error";
        else code = switch (state) { case "3" -> "idle"; case "4" -> "printing"; default -> "unknown"; };
        if (!code.equals("offline")) {
            String serial = cups.config.usbSerial();
            if (serial == null || serial.isBlank()) {
                String uri = first(printer, "device-uri", "");
                var match = java.util.regex.Pattern.compile("[?&]serial=([^&#]+)").matcher(uri);
                if (match.find()) serial = match.group(1);
            }
            var presence = UsbPresence.read(cups.config.usbSysRoot(), serial);
            if (presence == UsbPresence.ABSENT) code = "offline";
            else if (presence == UsbPresence.UNKNOWN && code.equals("idle")) code = "queue_idle";
        }
        return Map.of("printer", cups.config.printer(), "state", code, "accepting", accepting,
            "message", message, "reasons", reasons);
    }

    record Job(int id, String title, int state) {}

    @GetMapping("/jobs")
    List<Job> jobs() {
        var params = new ArrayList<Attr>();
        params.add(new Attr(0x44, "which-jobs", "not-completed"));
        params.addAll(Attr.requested("job-id", "job-name", "job-state"));
        return cups.call(0x0a, params, null, 2).stream().map(g -> new Job(
            Integer.parseInt(first(g, "job-id", "0")), first(g, "job-name", "未命名文件"),
            Integer.parseInt(first(g, "job-state", "0")))).toList();
    }

    @PostMapping(value="/jobs", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(CREATED)
    Map<String,String> submit(@RequestParam("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) throw new ResponseStatusException(BAD_REQUEST, "请选择非空文件");
        String title = Objects.toString(file.getOriginalFilename(), "document").replaceAll("[\\p{Cntrl}/\\\\]", "_");
        if (title.isBlank() || title.getBytes(StandardCharsets.UTF_8).length > 255)
            throw new ResponseStatusException(BAD_REQUEST, "文件名为空或过长");
        byte[] header;
        try (var input = file.getInputStream()) { header = input.readNBytes(8); }
        String mime;
        if (new String(header, StandardCharsets.US_ASCII).startsWith("%PDF-")) mime = "application/pdf";
        else if (header.length >= 3 && header[0] == -1 && header[1] == (byte)0xd8 && header[2] == -1) mime = "image/jpeg";
        else if (Arrays.equals(header, new byte[]{(byte)137,80,78,71,13,10,26,10})) mime = "image/png";
        else throw new ResponseStatusException(UNSUPPORTED_MEDIA_TYPE, "仅支持 PDF、JPEG 和 PNG 文件");

        Path temp = Files.createTempFile("print-", ".upload");
        try {
            file.transferTo(temp);
            var result = cups.call(2, List.of(new Attr(0x42, "job-name", title),
                new Attr(0x49, "document-format", mime)), temp, 2);
            if (result.isEmpty() || !result.get(0).containsKey("job-id"))
                throw new ResponseStatusException(BAD_GATEWAY, "提交结果未知，请先检查队列");
            return Map.of("id", first(result.get(0), "job-id", ""));
        } finally { Files.deleteIfExists(temp); }
    }

    @DeleteMapping("/jobs/{id}")
    @ResponseStatus(NO_CONTENT)
    void cancel(@PathVariable int id) {
        if (jobs().stream().noneMatch(j -> j.id() == id))
            throw new ResponseStatusException(CONFLICT, "任务已结束或不在当前队列");
        cups.call(8, List.of(Attr.integer("job-id", id)), null, 2);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> error(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("error", ex.getReason()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooLarge() {
        return ResponseEntity.status(PAYLOAD_TOO_LARGE).body(Map.of("error", "文件超出上传限制"));
    }
}
