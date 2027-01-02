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
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.cfg.MutableCoercionConfig;
import com.fasterxml.jackson.databind.deser.DeserializationProblemHandler;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.type.LogicalType;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lolobored.banktivitysync.model.config.Account;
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
  private static final Pattern DUPLICATE_KEY = Pattern.compile("Duplicate field '(.*)'");

  private ConfigReader() {}

  /**
   * @param sites the enabled ones
   * @param disabledPolicies the policies with a Banktivity account of a disabled site, only to
   *     recognise their dividends' credits. Just their id and that account, and nothing is checked
   */
  public record Config(List<Site> sites, List<Account> disabledPolicies) {}

  /** Only the enabled sites: see {@link #readConfig}. */
  public static List<Site> read(String json) throws ConfigException {
    return readConfig(json).sites();
  }

  /**
   * Returns the sites in the file's order, with their defaults filled in. Disabled sites are left
   * out, and nothing of them is read but the policies of Great Eastern. Whether the sites make
   * sense is checked by {@link ConfigValidationService}.
   *
   * @throws ConfigException listing everything that can't be read
   */
  public static Config readConfig(String json) throws ConfigException {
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
    List<Account> disabledPolicies = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : root.properties()) {
      readSite(entry.getKey(), entry.getValue(), sites, disabledPolicies, problems);
    }
    if (!problems.isEmpty()) throw new ConfigException(problems);
    return new Config(sites, disabledPolicies);
  }

  /** What can't be a policy is ignored, as nothing of a disabled site is checked. */
  private static List<Account> policies(JsonNode accounts) {
    List<Account> policies = new ArrayList<>();
    for (JsonNode account : accounts) {
      String id = account.path("id").asText("");
      String banktivityAccount = account.path("banktivityAccount").asText("");
      if (id.isBlank() || banktivityAccount.isBlank()) continue;
      Account policy = new Account();
      policy.setId(id);
      policy.setBanktivityAccount(banktivityAccount);
      policies.add(policy);
    }
    return policies;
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
      throw problem(syntaxProblem(e));
    }
  }

  /**
   * Says where the file is wrong. Problems are logged, and Jackson's own message can quote the
   * file, password included: only a repeated name is taken from it.
   */
  private static String syntaxProblem(JsonProcessingException e) {
    JsonLocation location = e.getLocation();
    String where =
        location == null
            ? ""
            : " (line " + location.getLineNr() + ", column " + location.getColumnNr() + ")";
    Matcher duplicate = DUPLICATE_KEY.matcher(e.getOriginalMessage());
    if (duplicate.matches()) {
      return "\"" + duplicate.group(1) + "\" is used twice" + where + ".";
    }
    return "The file can't be read" + where + ": check the quotes, commas and brackets there.";
  }

  private static void readSite(
      String name,
      JsonNode node,
      List<Site> sites,
      List<Account> disabledPolicies,
      List<String> problems) {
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
      if (KnownSite.find(name).map(KnownSite::paysDividendsElsewhere).orElse(false)) {
        disabledPolicies.addAll(policies(fields.path("accounts")));
      }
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
      // not Jackson's message, which quotes the value
      problems.add(where + ": " + field(e) + " has the wrong type.");
    } catch (IOException e) {
      problems.add(where + ": can't be read.");
    }
    unknown.forEach(field -> problems.add(where + ": unknown field \"" + field + "\"."));
  }

  /** Reads one site, collecting its unknown fields instead of stopping at the first one. */
  private static Site bind(ObjectNode fields, List<String> unknown) throws IOException {
    return JsonMapper.builder()
        // a value is taken as written or refused: 0.9 isn't 0, and "" isn't the default
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .withCoercionConfig(LogicalType.Integer, ConfigReader::refuseEmptyString)
        .withCoercionConfig(LogicalType.Float, ConfigReader::refuseEmptyString)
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

  private static void refuseEmptyString(MutableCoercionConfig coercion) {
    coercion.setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail);
  }

  /** The field a value couldn't be read into, such as {@code "waitTime"}. */
  private static String field(JsonMappingException e) {
    for (int i = e.getPath().size() - 1; i >= 0; i--) {
      String field = e.getPath().get(i).getFieldName();
      if (field != null) return "\"" + field + "\"";
    }
    return "a value";
  }

  private static ConfigException problem(String problem) {
    return new ConfigException(List.of(problem));
  }
}
