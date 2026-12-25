package com.dailyupdates.media.api;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.media.application.FileService;
import com.dailyupdates.media.domain.FileType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/files")
class FileController {

    record StartUpload(@NotBlank String projectId,
                       @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\p{Cntrl}/\\\\]*", message = "must be a file name, without a folder") String name,
                       @NotBlank String contentType,
                       @Min(1) @Max(value = FileService.MAX_BYTES, message = "must be at most 10 MB") long sizeBytes) {
    }

    private final FileService files;

    FileController(FileService files) {
        this.files = files;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    FileService.Upload start(@AuthenticationPrincipal CurrentPerson me, @Valid @RequestBody StartUpload request) {
        FileType type = FileType.of(request.contentType())
                .orElseThrow(() -> ApiException.invalid("FILE_TYPE_NOT_SUPPORTED", "Only JPEG, PNG, HEIC and PDF files can be attached"));
        return files.start(me, new FileService.NewFile(request.projectId(), request.name(), type, request.sizeBytes()));
    }

    @PostMapping("/{fileId}/complete")
    FileService.View complete(@AuthenticationPrincipal CurrentPerson me, @PathVariable String fileId) {
        return files.complete(me, fileId);
    }

    @GetMapping("/{fileId}")
    FileService.View get(@AuthenticationPrincipal CurrentPerson me, @PathVariable String fileId) {
        return files.get(me, fileId);
    }

    @GetMapping("/{fileId}/link")
    FileService.Link link(@AuthenticationPrincipal CurrentPerson me, @PathVariable String fileId) {
        return files.link(me, fileId);
    }

    @DeleteMapping("/{fileId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentPerson me, @PathVariable String fileId) {
        files.delete(me, fileId);
    }
}
