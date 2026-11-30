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

  private static final String KNOWN_MEMBER = "\uE000";
  private static final Pattern JOINT_CREDIT =
      Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(feat|featuring|ft|x)(?![\\p{L}\\p{N}])|[&+×]");
  private static final Pattern DECORATIVE_LABEL =
      Pattern.compile(
          "(?iu)[\\[【(]\\s*(?:[248]k|4320p|2160p|1440p|1080p|720p|hd|fhd|uhd)\\s*[\\]】)]");
  private static final Pattern COVER_LABEL =
      Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(cover|covered|by)(?![\\p{L}\\p{N}])");
  private static final Pattern CREDIT_PUNCTUATION =
      Pattern.compile("[^\\p{L}\\p{M}\\p{N}\\p{Co}]+");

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
    // Validate every explicit joining credit, regardless of title separators or label placement.
    // Unknown collaborator names must never disappear with decorative/parenthesized text.
    if (hasUnresolvedJointCredit(title, mentioned)) return no("PARTICIPANTS_UNCONFIRMED");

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

  private boolean hasUnresolvedJointCredit(String title, List<Member> mentioned) {
    // Only substitutions of registered aliases may introduce the marker.
    String credit = title.replace(KNOWN_MEMBER, " ");
    for (String name :
        mentioned.stream()
            .flatMap(m -> m.names().stream())
            .map(SearchText::normalize)
            .filter(n -> !n.isEmpty())
            .distinct()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .toList()) {
      credit =
          credit.replaceAll(
              "(?<![\\p{L}\\p{N}])" + Pattern.quote(name) + "(?![\\p{L}\\p{N}])", KNOWN_MEMBER);
    }
    credit = DECORATIVE_LABEL.matcher(credit).replaceAll(" ");
    credit = COVER_LABEL.matcher(credit).replaceAll(" ");
    var joints = JOINT_CREDIT.matcher(credit);
    while (joints.find()) {
      String before =
          CREDIT_PUNCTUATION.matcher(credit.substring(0, joints.start())).replaceAll(" ").strip();
      String after =
          CREDIT_PUNCTUATION.matcher(credit.substring(joints.end())).replaceAll(" ").strip();
      if (!before.endsWith(KNOWN_MEMBER) || !after.startsWith(KNOWN_MEMBER)) return true;
    }
    return false;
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
