package org.lolobored.banktivitysync.service.config;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.deser.DeserializationProblemHandler;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.lolobored.banktivitysync.model.config.Site;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads banktivity-sync.json: an object with one entry per site. Comments (// and block) and
 * trailing commas are allowed, to comment out entries.
 */
public final class ConfigReader {

  private static final Logger logger = LoggerFactory.getLogger(ConfigReader.class);

  private static final String ENABLED = "enabled";
  private static final int DEFAULT_WAIT_TIME = 60;

  private ConfigReader() {}

  /**
   * Returns the sites in the file's order, with their defaults filled in. Disabled sites are left
   * out, and what they contain isn't read. Whether the sites make sense is checked by {@link
   * ConfigValidationService}.
   *
   * @throws ConfigException listing everything that can't be read
   */
  public static List<Site> read(String json) throws ConfigException {
    JsonNode root = parse(json);
    if (root.isArray()) {
      throw problem(
          "This is the old format (a list of banks). See \"Converting banks.json and quotes.json\""
              + " in the README.");
    }
    if (!root.isObject()) {
      throw problem("The file must contain { \"site name\": { ... }, ... }.");
    }

    List<Site> sites = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : root.properties()) {
      readSite(entry.getKey(), entry.getValue(), sites, problems);
    }
    if (!problems.isEmpty()) throw new ConfigException(problems);
    return sites;
  }

  private static JsonNode parse(String json) throws ConfigException {
    try {
      return JsonMapper.builder()
          .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
          .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          // a brace too many must not drop the sites after it
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build()
          .readTree(json);
    } catch (JsonProcessingException e) {
      JsonLocation location = e.getLocation();
      String where = location == null ? "" : " (line " + location.getLineNr() + ")";
      throw problem("The file can't be read" + where + ": " + e.getOriginalMessage());
    }
  }

  private static void readSite(
      String name, JsonNode node, List<Site> sites, List<String> problems) {
    String where = "Site [" + name + "]";
    if (!(node instanceof ObjectNode fields)) {
      problems.add(where + ": must be { ... }.");
      return;
    }
    JsonNode enabled = fields.remove(ENABLED);
    if (enabled != null && !enabled.isBoolean()) {
      problems.add(where + ": \"enabled\" must be true or false.");
      return;
    }
    if (enabled != null && !enabled.booleanValue()) {
      logger.info("Skipping disabled site [{}]", name);
      return;
    }

    List<String> unknown = new ArrayList<>();
    // the name is the site's key, not a field of the file
    if (fields.remove("name") != null) unknown.add("name");
    try {
      Site site = bind(fields, unknown);
      site.setName(name);
      KnownSite.find(name)
          .ifPresent(known -> {
            if (site.getUrl() == null) site.setUrl(known.url());
            if (site.getWaitTime() == null) site.setWaitTime(known.waitTime());
          });
      if (site.getWaitTime() == null) site.setWaitTime(DEFAULT_WAIT_TIME);
      if (site.getAccounts().stream().anyMatch(Objects::isNull)) {
        problems.add(where + ": \"accounts\" has an empty entry.");
      }
      sites.add(site);
    } catch (JsonMappingException e) {
      problems.add(where + ": " + path(e) + "can't be read: " + e.getOriginalMessage());
    } catch (IOException e) {
      problems.add(where + ": can't be read: " + e.getMessage());
    }
    unknown.forEach(field -> problems.add(where + ": unknown field \"" + field + "\"."));
  }

  /** Reads one site, collecting its unknown fields instead of stopping at the first one. */
  private static Site bind(ObjectNode fields, List<String> unknown) throws IOException {
    return JsonMapper.builder()
        .addHandler(
            new DeserializationProblemHandler() {
              @Override
              public boolean handleUnknownProperty(
                  DeserializationContext context,
                  JsonParser parser,
                  JsonDeserializer<?> deserializer,
                  Object beanOrClass,
                  String propertyName)
                  throws IOException {
                unknown.add(propertyName);
                parser.skipChildren();
                return true;
              }
            })
        .build()
        .treeToValue(fields, Site.class);
  }

  /** The field a value couldn't be read into, such as {@code "waitTime" }. */
  private static String path(JsonMappingException e) {
    for (int i = e.getPath().size() - 1; i >= 0; i--) {
      String field = e.getPath().get(i).getFieldName();
      if (field != null) return "\"" + field + "\" ";
    }
    return "";
  }

  private static ConfigException problem(String problem) {
    return new ConfigException(List.of(problem));
  }
}
