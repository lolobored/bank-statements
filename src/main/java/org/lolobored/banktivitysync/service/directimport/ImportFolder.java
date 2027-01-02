package org.lolobored.banktivitysync.service.directimport;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.commons.io.FileUtils;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;

/**
 * One direct import on disk: a copy of the vault made just before it, and the list of the
 * transactions it created.
 */
class ImportFolder {

  static final int KEPT = 3;

  private static final String NAME_PATTERN = "\\d{4}-\\d{2}-\\d{2}_\\d{6}(-\\d+)?";
  private static final String CREATED = "created.jsonl";
  private static final String UNDONE = "undone.jsonl";
  private static final String MATCHED = "matched.jsonl";
  private static final String UNMATCHED = "unmatched.jsonl";

  /** There while a write goes on, and after one that didn't say what it created. */
  private static final String WRITING = "writing";

  private static final ObjectMapper JSON =
      new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  /** What was created, to check before undoing that it is still the same transaction. */
  record Created(long id, String date, String title, List<NewTransaction.Line> lines) {}

  /** An entry of the user that was about to be marked as matched, with what to undo it. */
  record Matched(long lineId, String details, String title, String date, String account) {}

  private final Path path;

  private ImportFolder(Path path) {
    this.path = path;
  }

  /** Copies the vault into a new folder. A failed copy leaves nothing behind. */
  static ImportFolder create(Path parent, Path vault) throws IOException {
    Files.createDirectories(parent);
    String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss"));
    Path path = parent.resolve(name);
    for (int i = 2; Files.exists(path); i++) path = parent.resolve(name + "-" + i);
    Files.createDirectory(path);
    ImportFolder folder = new ImportFolder(path);
    try {
      copy(vault, path.resolve(vault.getFileName()));
    } catch (IOException | RuntimeException e) {
      folder.delete();
      throw e;
    }
    return folder;
  }

  /** The latest import that created something, or may have, and wasn't undone. */
  static Optional<ImportFolder> latestToUndo(Path parent) throws IOException {
    return all(parent).stream()
        .filter(f -> f.has(CREATED) || f.has(MATCHED) || f.isUnclear())
        .reduce((first, second) -> second);
  }

  /**
   * Whether it isn't known what this import created, if anything. A copy made by an undo, or
   * interrupted before the first write, isn't concerned.
   */
  boolean isUnclear() {
    return has(WRITING) && !has(CREATED) && !has(UNDONE) && !has(MATCHED) && !has(UNMATCHED);
  }

  private boolean has(String name) {
    return Files.exists(path.resolve(name));
  }

  /** To call just before each write. */
  void writing() throws IOException {
    Files.writeString(path.resolve(WRITING), "");
  }

  /** To call when the write is known to have created nothing. */
  void wroteNothing() throws IOException {
    Files.deleteIfExists(path.resolve(WRITING));
  }

  /** Deletes all but the latest imports. Anything else in the folder is left alone. */
  static void prune(Path parent) throws IOException {
    List<ImportFolder> all = all(parent);
    for (ImportFolder old : all.subList(0, Math.max(0, all.size() - KEPT))) old.delete();
  }

  /** Written at once, so an interrupted import can be undone too. */
  void record(long id, NewTransaction tx) throws IOException {
    String line =
        JSON.writeValueAsString(new Created(id, tx.date().toString(), tx.title(), tx.lines()));
    Files.writeString(
        path.resolve(CREATED), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }

  List<Created> created() throws IOException {
    return read(CREATED, new TypeReference<>() {});
  }

  /**
   * To call before the entry is marked: if the write doesn't say how it ended, an undo then still
   * knows about it. Undoing one that wasn't marked does nothing.
   */
  void recordMatch(Matched match) throws IOException {
    Files.writeString(
        path.resolve(MATCHED),
        JSON.writeValueAsString(match) + "\n",
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND);
  }

  /** To call when Banktivity refused to mark the last one recorded. */
  void forgetLastMatch() throws IOException {
    List<String> lines = Files.readAllLines(path.resolve(MATCHED));
    Path kept = path.resolve(MATCHED + ".tmp");
    Files.write(kept, lines.subList(0, lines.size() - 1));
    Files.move(kept, path.resolve(MATCHED), StandardCopyOption.REPLACE_EXISTING);
  }

  List<Matched> matched() throws IOException {
    return read(MATCHED, new TypeReference<>() {});
  }

  private <T> List<T> read(String name, TypeReference<T> type) throws IOException {
    List<T> values = new ArrayList<>();
    if (!has(name)) return values;
    for (String line : Files.readAllLines(path.resolve(name))) {
      if (!line.isBlank()) values.add(JSON.readValue(line, type));
    }
    return values;
  }

  void markUndone() throws IOException {
    rename(CREATED, UNDONE);
    rename(MATCHED, UNMATCHED);
  }

  private void rename(String from, String to) throws IOException {
    if (!has(from)) return;
    Files.move(path.resolve(from), path.resolve(to), StandardCopyOption.REPLACE_EXISTING);
  }

  void delete() throws IOException {
    FileUtils.deleteDirectory(path.toFile());
  }

  @Override
  public String toString() {
    return path.toString();
  }

  /** Oldest first: the names sort by time. */
  private static List<ImportFolder> all(Path parent) throws IOException {
    if (!Files.isDirectory(parent)) return List.of();
    try (Stream<Path> children = Files.list(parent)) {
      return children
          .filter(Files::isDirectory)
          .filter(p -> p.getFileName().toString().matches(NAME_PATTERN))
          .sorted(Comparator.comparing(p -> p.getFileName().toString()))
          .map(ImportFolder::new)
          .toList();
    }
  }

  private static void copy(Path from, Path to) throws IOException {
    if (!Files.isDirectory(from)) throw new IOException("no vault at " + from);
    List<Path> sources;
    try (Stream<Path> walk = Files.walk(from)) {
      sources = walk.toList();
    }
    for (Path source : sources) {
      Path target = to.resolve(from.relativize(source).toString());
      if (Files.isDirectory(source)) Files.createDirectories(target);
      else Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES);
    }
  }
}
