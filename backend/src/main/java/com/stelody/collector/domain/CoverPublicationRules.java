package com.stelody.collector.domain;

import com.stelody.catalog.domain.SearchText;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** Resolves registered member names and aliases. Upload ownership is never participant evidence. */
public final class CoverPublicationRules {
  public static final String VERSION = "member-names-v2";

  public record Member(UUID id, long version, List<String> names) {}

  public record Result(Member member, String reason, List<Member> participants) {
    public Result(Member member, String reason) {
      this(member, reason, member == null ? List.of() : List.of(member));
    }

    public boolean eligible() {
      return !participants.isEmpty();
    }
  }

  private static final Pattern AMBIGUOUS =
      Pattern.compile(
          "(?iu)(?<![\\p{L}\\p{N}])(shorts?|clips?|live|livestream|teaser|trailer|preview|medley|mashup|guest|reaction|relay|remix|instrumental)(?![\\p{L}\\p{N}])|쇼츠|클립|메들리|다시보기|미리보기|歌枠|切り抜き|合唱");

  public Result decide(
      VideoObservation video,
      DiscoveryRules.Decision classification,
      List<Member> members,
      Instant now) {
    if (!classification.suggestedType().equals("COVER")
        || !classification.disposition().equals("REVIEW")) return no(classification.reason());
    if (video.title() == null
        || video.title().isBlank()
        || video.publishedAt() == null
        || video.channelId() == null) return no("REQUIRED_FIELDS_MISSING");
    if (video.publishedAt().isAfter(now)) return no("PUBLICATION_PENDING");
    // Completed broadcasts also report "none"; durable broadcast metadata takes precedence.
    if (video.liveStreamingDetailsPresent()) return no("LIVE_BROADCAST_METADATA_PRESENT");
    if (!"none".equals(video.liveBroadcastContent())) return no("LIVE_STATUS_UNCONFIRMED");
    // Review short/unknown-length uploads; duration alone never excludes or labels a Short.
    if (video.durationSeconds() == null || video.durationSeconds() <= 180)
      return no("FULL_LENGTH_UNCONFIRMED");
    if (video.title().length() > 300 || SearchText.normalize(video.title()).length() > 400)
      return no("DISPLAY_TITLE_TOO_LONG");
    return participants(video.title(), members);
  }

  /** Credit evidence only; this does not authorize publication or bypass video checks. */
  public Result participants(String sourceTitle, List<Member> members) {
    String title = SearchText.normalize(sourceTitle);
    if (AMBIGUOUS.matcher(title).find()) return no("PARTICIPATION_OR_CONTENT_AMBIGUOUS");
    if (RuleConfiguration.matches(
        List.of(
            new RuleConfiguration.Marker("original", RuleConfiguration.Match.WORD),
            new RuleConfiguration.Marker("오리지널", RuleConfiguration.Match.PHRASE)),
        title)) return no("CONTENT_TYPE_CONFLICT");
    var mentioned =
        members.stream().filter(m -> m.names().stream().anyMatch(n -> contains(title, n))).toList();
    if (mentioned.isEmpty()) return no("PARTICIPANTS_UNCONFIRMED");
    // Only explicit joint-credit evidence needs an unresolved-participant check.
    // Decorative text or cover-marker placement does not gate ordinary member recognition.
    var coveredBy = Pattern.compile("(?iu)covered\\s+by\\s+(.+)$").matcher(title);
    boolean explicitBy = coveredBy.find();
    int slash = title.lastIndexOf('/');
    boolean trailingSlash =
        slash >= 0 && slash > title.lastIndexOf(']') && slash > title.lastIndexOf('】');
    String credit = explicitBy ? coveredBy.group(1) : title.substring(slash + 1);
    boolean jointCredit =
        Pattern.compile(
                "(?iu)(?<![\\p{L}\\p{N}])(feat|featuring|ft|duet|collab|collaboration|chorus|x)(?![\\p{L}\\p{N}])|[&+×]|합창|콜라보|듀엣")
            .matcher(credit)
            .find();
    if ((explicitBy || trailingSlash) && jointCredit) {
      for (String name :
          mentioned.stream()
              .flatMap(m -> m.names().stream())
              .map(SearchText::normalize)
              .sorted(java.util.Comparator.comparingInt(String::length).reversed())
              .toList())
        credit =
            credit.replaceAll(
                "(?<![\\p{L}\\p{N}])" + Pattern.quote(name) + "(?![\\p{L}\\p{N}])", " ");
      credit =
          credit
              .replaceAll("\\([\\p{L}\\p{M} .’'_-]+\\)", " ")
              .replaceAll(
                  "(?iu)(?<![\\p{L}\\p{N}])(cover|covered|by|feat|featuring|ft|duet|collab|collaboration|chorus|x)(?![\\p{L}\\p{N}])|합창|콜라보|듀엣",
                  " ")
              .replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "");
      if (!credit.isEmpty()) return no("PARTICIPANTS_UNCONFIRMED");
    } else if (Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(feat|featuring|ft)(?![\\p{L}\\p{N}])")
        .matcher(title)
        .find()) return no("PARTICIPANTS_UNCONFIRMED");

    if (mentioned.size() == 1
        && Pattern.compile(
                "(?iu)(?<![\\p{L}\\p{N}])(duet|collab|collaboration|chorus|x)(?![\\p{L}\\p{N}])|합창|콜라보|듀엣")
            .matcher(title)
            .find()) return no("PARTICIPANTS_UNCONFIRMED");

    // An alias shared by distinct members cannot identify either member reliably.
    for (var member : mentioned)
      for (String name : member.names()) {
        if (contains(title, name)
            && mentioned.stream()
                    .filter(
                        m ->
                            m.names().stream()
                                .anyMatch(
                                    n ->
                                        SearchText.normalize(n).equals(SearchText.normalize(name))))
                    .count()
                > 1) return no("PARTICIPANTS_UNCONFIRMED");
      }
    return new Result(
        mentioned.getFirst(),
        mentioned.size() == 1 ? "EXPLICIT_SOLO_COVER_CREDIT" : "EXPLICIT_MEMBER_COVER_CREDIT",
        mentioned);
  }

  private boolean contains(String title, String name) {
    String n = SearchText.normalize(name);
    return !n.isEmpty()
        && Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(n) + "(?![\\p{L}\\p{N}])")
            .matcher(title)
            .find();
  }

  private Result no(String reason) {
    return new Result(null, reason);
  }
}
