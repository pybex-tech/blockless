package com.dailyupdates.updates.infrastructure;

import java.util.List;

import com.dailyupdates.common.clients.InternalService;
import com.dailyupdates.common.clients.ServiceTokens;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.updates.application.Files;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@Component
class HttpFiles implements Files {

    record Claim(String claimId, String organisationId, String personId, String projectId, List<String> fileIds) {
    }

    private final InternalService media;

    HttpFiles(RestClient.Builder builder, ServiceTokens tokens, @Value("${app.media-url}") String mediaUrl) {
        this.media = new InternalService("media-service", mediaUrl, builder, tokens);
    }

    @Override
    public void claim(CurrentPerson me, String claimId, String projectId, List<String> fileIds) {
        try {
            media.call("Files can't be attached right now. Try again in a minute, or post without them",
                    http -> http.post().uri("/internal/files/claim")
                            .body(new Claim(claimId, me.organisationId(), me.id(), projectId, fileIds))
                            .retrieve().toBodilessEntity());
        } catch (HttpClientErrorException.Conflict e) {
            throw ApiException.conflict("FILE_NOT_READY", "One of these files hasn't finished uploading, or is already attached");
        }
    }
}
