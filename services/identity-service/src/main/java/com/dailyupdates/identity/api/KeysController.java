package com.dailyupdates.identity.api;

import java.util.Map;

import com.dailyupdates.identity.application.SigningKeys;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
class KeysController {

    private final SigningKeys keys;

    KeysController(SigningKeys keys) {
        this.keys = keys;
    }

    @GetMapping("/internal/.well-known/jwks.json")
    Map<String, Object> publicKeys() {
        return keys.publicKeys().toJSONObject(true);
    }
}
