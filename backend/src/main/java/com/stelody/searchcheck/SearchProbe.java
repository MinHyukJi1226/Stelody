package com.stelody.searchcheck;

import com.stelody.collector.config.CollectorSettings;
import com.stelody.collector.domain.CollectionBudget;
import com.stelody.collector.domain.CollectionFailure;
import com.stelody.collector.youtube.YouTubeApiClient;
import java.util.Map;

/** Search absence is a heuristic, never evidence of a YouTube enforcement decision. */
public final class SearchProbe {
  private final YouTubeApiClient api;

  public SearchProbe(CollectorSettings settings) {
    api = new YouTubeApiClient(settings, duration -> Thread.sleep(duration));
  }

  public boolean found(String query, String youtubeId, CollectionBudget budget) {
    var result =
        api.get(
            "search",
            Map.of(
                "part",
                "snippet",
                "type",
                "video",
                "q",
                query,
                "maxResults",
                "50",
                "order",
                "relevance",
                "regionCode",
                "KR",
                "relevanceLanguage",
                "ko",
                "safeSearch",
                "none"),
            budget);
    if (!result.path("items").isArray()) throw invalid();
    boolean found = false;
    for (var item : result.path("items")) {
      var id = item.path("id").path("videoId");
      if (!id.isString() || !id.asText().matches("[A-Za-z0-9_-]{11}")) throw invalid();
      if (youtubeId.equals(id.asText())) found = true;
    }
    return found;
  }

  private static CollectionFailure invalid() {
    return new CollectionFailure("INVALID_SEARCH_RESPONSE", false);
  }
}
