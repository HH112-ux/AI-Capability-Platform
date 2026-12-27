package io.github.hh112ux.platform.access;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/integrations/idp/revocation-events")
public class IdpRevocationController {

    private final IdpRevocationSyncService service;

    public IdpRevocationController(IdpRevocationSyncService service) {
        this.service = service;
    }

    @PostMapping
    @SecurityRequirements
    public ResponseEntity<IdpRevocationEventResponse> receive(
            @RequestHeader(value = "X-IdP-Key-Id", required = false) String keyId,
            @RequestHeader(value = "X-IdP-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-IdP-Event-Id", required = false) String eventId,
            @RequestHeader(value = "X-IdP-Signature", required = false) String signature,
            @RequestBody byte[] body) {
        return ResponseEntity.ok(service.receive(keyId, timestamp, eventId, signature, body));
    }
}
