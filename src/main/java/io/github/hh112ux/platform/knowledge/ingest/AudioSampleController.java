package io.github.hh112ux.platform.knowledge.ingest;

import java.io.IOException;
import java.util.UUID;

import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.ingest.AudioSamples.AudioSample;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
class AudioSampleController {
    private final CallerResolver callers;
    private final AudioSamples samples;
    private final KnowledgeFileScanner scanner;

    AudioSampleController(CallerResolver callers, AudioSamples samples, KnowledgeFileScanner scanner) {
        this.callers = callers;
        this.samples = samples;
        this.scanner = scanner;
    }

    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping(path = "/admin/knowledge/{spaceKey}/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AudioSample> uploadAudio(@PathVariable String applicationId, @PathVariable String spaceKey,
                                               @RequestParam MultipartFile file, Authentication authentication) {
        var caller = callers.require(applicationId, authentication);
        caller.require("knowledge.manage");
        caller.require("knowledge.read");
        String name = file.getOriginalFilename();
        if (!PcmWave.MIME.equalsIgnoreCase(file.getContentType()) || name == null
                || !name.matches("(?i)[a-z0-9][a-z0-9_-]{0,119}\\.wav")) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_AUDIO",
                    "Use audio/wav and a simple .wav filename (letters, digits, hyphen or underscore).");
        }
        try (var stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes(PcmWave.MAX_BYTES + 1);
            PcmWave.validate(bytes);
            scanner.check(bytes);
            return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                    .body(samples.register(caller, spaceKey, name, bytes));
        } catch (IOException e) {
            throw ApiException.badRequest("UPLOAD_FAILED", "Cannot read the audio sample.");
        }
    }

    @GetMapping("/audio/{objectId}")
    public ResponseEntity<AudioSample> audioMetadata(@PathVariable String applicationId, @PathVariable UUID objectId,
                                                 Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(samples.visible(callers.require(applicationId, authentication), objectId));
    }
}
