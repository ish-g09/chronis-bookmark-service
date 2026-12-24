package com.chronis.bookmark.api;

import com.chronis.bookmark.service.SyntheticEventService;
import com.chronis.bookmark.service.SyntheticEventService.SyntheticBookmarkEvent;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ml")
public class MlSyntheticController {

    private final SyntheticEventService syntheticEventService;

    public MlSyntheticController(SyntheticEventService syntheticEventService) {
        this.syntheticEventService = syntheticEventService;
    }

    @GetMapping("/synthetic-events")
    public List<SyntheticBookmarkEvent> getSyntheticEvents(
            @RequestParam(defaultValue = "25") int count,
            @RequestParam(defaultValue = "42") long seed) {
        return syntheticEventService.generateBatch(count, seed);
    }
}
