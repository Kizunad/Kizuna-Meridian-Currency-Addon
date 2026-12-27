package dev.kizuna.meridian.currency;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.kizuna.meridian.persistence.DurableStateFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 一个世界一份写前日志；记录落盘即决定交割，可从任意一侧的旧存档恢复。
 *
 * <p>每笔记双方成交后的整幅库存，补档时后一笔盖过前一笔，所以每个账户只有最近一笔的库存有用。
 * 更早的由 {@link #tidy} 删掉库存，只留回执，挪进 receipts/；开服只读还留在外面的那些，旧回执用到才读。
 */
final class CurrencyJournal {
    record Slot(int index, JsonElement stack) {}
    /** 一侧成交后的库存。carried 是玩家整份随身存档（见 {@link #pack}）；钱匣、生物和旧流水没有，为 null。 */
    record Image(List<Slot> slots, String carried) {}
    /** payer、payee 两列沿用旧流水的写法，随身存档另列，旧文件照样读得出。库存被后来的交易盖过去的一侧是 null。 */
    record Entry(CurrencyService.Receipt receipt, List<Slot> payer, List<Slot> payee,
                 String payerCarried, String payeeCarried) {
        Entry(CurrencyService.Receipt receipt, Image payer, Image payee) {
            this(receipt, payer.slots(), payee.slots(), payer.carried(), payee.carried());
        }

        /** 这个账户成交后的库存；已经被后来的交易盖过去的返回 null。 */
        Image image(String account) {
            boolean paid = receipt.parties().payer().equals(account);
            var slots = paid ? payer : payee;
            return slots == null ? null : new Image(slots, paid ? payerCarried : payeeCarried);
        }

        Entry without(String account) {
            return receipt.parties().payer().equals(account)
                    ? new Entry(receipt, null, payee, null, payeeCarried)
                    : new Entry(receipt, payer, null, payerCarried, null);
        }
    }
    /** 商人到摊、撤摊。每个商人最近一笔要一直留着，开服时靠它知道人还在不在。 */
    private static final String ARRIVE = "merchant_arrive";
    static final String DEPART = "merchant_depart";
    /** 一次存世界最多收拾几笔：每笔都要刷盘，旧世界攒下的分几次收拾完。 */
    static final int TIDY_LIMIT = 64;
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_currency");
    private static final Gson JSON = new Gson();
    private static final DurableStateFile.DirectorySync DIRECTORY_SYNC =
            DurableStateFile.directorySync(System.getProperty("os.name"));

    private final Path directory;
    private final Path receipts;
    /** 还没挪进 receipts/ 的流水。 */
    private final Map<UUID, Entry> operations = new HashMap<>();
    /** 每个账户还用得着库存的流水，按流水号从旧到新。 */
    private final Map<String, List<UUID>> byAccount = new HashMap<>();
    private final Map<String, UUID> stays = new HashMap<>();
    /** 内存里已经删掉库存、盘上还没改的流水。 */
    private final Set<UUID> untidy = new LinkedHashSet<>();
    private long latest;
    private UncheckedIOException writeFailure;

    CurrencyJournal(Path directory) {
        this.directory = directory;
        this.receipts = directory.resolve("receipts");
        try {
            Files.createDirectories(receipts);
            Files.createDirectories(directory.resolve("tills"));
            Files.createDirectories(directory.resolve("merchant-tickets"));
            // 世界目录先落盘，首次开服立即断电也能找到已确认交易。
            syncDirectory(directory.getParent());
            syncDirectory(directory);
            try (var files = Files.list(directory)) {
                var entries = new ArrayList<Entry>();
                for (var file : files.filter(path -> path.toString().endsWith(".json")).toList()) {
                    entries.add(JSON.fromJson(Files.readString(file), Entry.class));
                }
                entries.sort(Comparator.comparingLong(entry -> entry.receipt().revision()));
                entries.forEach(this::index);
            }
            requireComplete();
            operations.values().stream().filter(this::settled).forEach(entry -> untidy.add(entry.receipt().operationId()));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    /** 流水号从一连到最近一笔，少一个就是丢了文件。挪到一半断电的，两处各有一份，只算一笔。 */
    private void requireComplete() throws IOException {
        long archived;
        try (var files = Files.list(receipts)) {
            archived = files.map(path -> path.getFileName().toString()).filter(name -> name.endsWith(".json"))
                    .filter(name -> !operations.containsKey(UUID.fromString(name.substring(0, name.length() - ".json".length()))))
                    .count();
        }
        if (archived + operations.size() != latest) {
            throw new IllegalStateException("交易流水缺失：最近一笔是第 " + latest + " 笔，只找到 "
                    + (archived + operations.size()) + " 笔");
        }
    }

    static String pack(byte[] data) {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new GZIPOutputStream(bytes)) {
            zip.write(data);
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    static byte[] unpack(String carried) {
        try (var zip = new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(carried)))) {
            return zip.readAllBytes();
        } catch (IOException broken) {
            throw new UncheckedIOException("流水里的随身存档损坏", broken);
        }
    }

    Entry find(UUID operation) {
        checkAvailable();
        var entry = operations.get(operation);
        if (entry != null) {
            return entry;
        }
        var path = file(receipts, operation);
        try {
            return Files.isRegularFile(path) ? JSON.fromJson(Files.readString(path), Entry.class) : null;
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    /** 这个账户水位之后、还没被盖过去的库存，从旧到新；依次换上就是最近一笔成交后的样子。 */
    List<Entry> historySince(String account, long watermark) {
        checkAvailable();
        return byAccount.getOrDefault(account, List.of()).stream().map(operations::get)
                .filter(entry -> entry.receipt().revision() > watermark).toList();
    }

    /** 商人最近一次是到摊还是撤摊；从没登记过的返回空。 */
    Optional<String> lastStay(String account) {
        checkAvailable();
        return Optional.ofNullable(stays.get(account)).map(operations::get).map(entry -> entry.receipt().order().kind());
    }

    long next() {
        return Math.incrementExact(latest);
    }

    boolean hasOpening(UUID id) {
        return Files.isRegularFile(directory.resolve("tills").resolve(id + ".json"));
    }

    List<JsonElement> openTill(UUID id, List<JsonElement> opening) {
        checkAvailable();
        var path = directory.resolve("tills").resolve(id + ".json");
        try {
            if (!Files.exists(path)) {
                if (opening.isEmpty()) {
                    throw new IllegalArgumentException("首次打开钱匣需指定真实库存和格数");
                }
                publish(path, JSON.toJson(opening));
            }
            return JsonParser.parseString(Files.readString(path)).getAsJsonArray().asList();
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    void append(Entry entry) {
        checkAvailable();
        var path = file(directory, entry.receipt().operationId());
        try {
            publish(path, JSON.toJson(entry));
        } catch (IOException error) {
            // 原子改名和目录刷盘之间报错时，当前进程不能再次分配同一流水号。
            writeFailure = new UncheckedIOException("流水写入结果待重新打开世界核对", error);
            throw writeFailure;
        }
        index(entry);
    }

    private void checkAvailable() {
        if (writeFailure != null) {
            throw writeFailure;
        }
    }

    private void index(Entry entry) {
        var receipt = entry.receipt();
        var operation = receipt.operationId();
        if (receipt.revision() <= latest || operations.putIfAbsent(operation, entry) != null) {
            throw new IllegalStateException("交易流水号或操作号重复");
        }
        latest = receipt.revision();
        var parties = receipt.parties();
        for (var account : List.of(parties.payer(), parties.payee())) {
            supersede(entry, account);
            if (receipt.order().kind().equals(ARRIVE) || receipt.order().kind().equals(DEPART)) {
                var previous = stays.put(account, operation);
                if (previous != null) {
                    untidy.add(previous);
                }
            }
        }
    }

    /** 这一笔盖过去的旧库存不再有用。旧版流水只记当时能用的格，新的没盖全就两份都留。 */
    private void supersede(Entry entry, String account) {
        var image = entry.image(account);
        if (image == null) {
            return;
        }
        var history = byAccount.computeIfAbsent(account, key -> new ArrayList<>());
        history.removeIf(old -> {
            var previous = operations.get(old);
            if (!covers(image, previous.image(account))) {
                return false;
            }
            operations.put(old, previous.without(account));
            untidy.add(old);
            return true;
        });
        history.add(entry.receipt().operationId());
    }

    private static boolean covers(Image image, Image old) {
        if (image.carried() == null && old.carried() != null) {
            return false;
        }
        var indices = image.slots().stream().map(Slot::index).collect(Collectors.toSet());
        return old.slots().stream().allMatch(slot -> indices.contains(slot.index()));
    }

    /** 只剩回执的流水，可以挪走了。 */
    private boolean settled(Entry entry) {
        var receipt = entry.receipt();
        var parties = receipt.parties();
        return entry.payer() == null && entry.payee() == null
                && !receipt.operationId().equals(stays.get(parties.payer()))
                && !receipt.operationId().equals(stays.get(parties.payee()));
    }

    /**
     * 照内存里的样子改盘上的旧流水，最多 limit 笔。盖过它们的那一笔早已刷盘，
     * 中途断电也只是多留一份旧的，下次开服会再认出来。
     */
    void tidy(int limit) {
        if (writeFailure != null) {
            return;
        }
        for (var operation : untidy.stream().limit(limit).toList()) {
            var entry = operations.get(operation);
            try {
                if (settled(entry)) {
                    publish(file(receipts, operation), JSON.toJson(entry));
                    Files.deleteIfExists(file(directory, operation));
                    operations.remove(operation);
                } else {
                    publish(file(directory, operation), JSON.toJson(entry));
                }
                untidy.remove(operation);
            } catch (IOException error) {
                LOGGER.warn("旧流水 {} 没收拾成，下次存世界再试", operation, error);
                return;
            }
        }
    }

    private static Path file(Path directory, UUID operation) {
        return directory.resolve(operation + ".json");
    }

    static void publish(Path path, String json) throws IOException {
        // 临时文件写齐并刷盘后才原子发布；恢复扫描仅接纳完整的 .json 文件。
        var directory = path.getParent();
        var temporary = Files.createTempFile(directory, "pending-", ".tmp");
        var buffer = ByteBuffer.wrap(json.getBytes(StandardCharsets.UTF_8));
        try (var out = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
            while (buffer.hasRemaining()) {
                out.write(buffer);
            }
            out.force(true /* metaData */);
        }
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
        syncDirectory(directory);
    }

    private static void syncDirectory(Path directory) throws IOException {
        // Windows 打不开目录通道（拒绝访问），和 Framework 的 DurableStateFile 一样只跳过目录同步，文件内容照常落盘。
        if (DIRECTORY_SYNC == DurableStateFile.DirectorySync.UNSUPPORTED) {
            return;
        }
        try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true /* metaData */);
        }
    }
}
