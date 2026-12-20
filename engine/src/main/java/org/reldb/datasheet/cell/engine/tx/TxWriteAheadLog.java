package org.reldb.datasheet.cell.engine.tx;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;

/**
 * Durable, fsynced, CRC32-framed NDJSON Write-Ahead Recovery Log (WAL) for 2PC transactions.
 *
 * <p>Frame format: {@code <crc32Hex>|<seq>|<json>\n} where the CRC32 covers the UTF-8 bytes
 * of {@code <seq>|<json>}. Incomplete or corrupt trailing bytes left by a torn crash write
 * are truncated on replay; isolated interior corruption is logged and skipped so subsequent
 * valid records remain recoverable.</p>
 */
@Slf4j
public final class TxWriteAheadLog implements AutoCloseable {

    public static final String WAL_FILE_NAME = "2pc-wal.log";
    public static final String COMPACT_TMP_NAME = "2pc-wal.log.compact.tmp";
    public static final int DEFAULT_COMPACTION_RECORD_THRESHOLD = 500;
    public static final long DEFAULT_COMPACTION_SIZE_BYTES = 1024L * 1024L;

    public record ReplayResult(
            List<TxWalRecord> records,
            long lastSequence,
            long validBytes,
            long corruptedTailBytesTruncated,
            int skippedCorruptRecords) {
    }

    public record WalStats(
            boolean enabled,
            String walPath,
            long fileSizeBytes,
            long recordCount,
            long lastSequence,
            long corruptedTailBytesTruncated,
            int skippedCorruptRecords) {
    }

    private final Path walDir;
    private final Path walPath;
    private final Path compactTmpPath;
    private final int compactionRecordThreshold;
    private final long compactionSizeBytes;

    private FileChannel channel;
    private long lastSequence;
    private long recordCount;
    private long corruptedTailBytesTruncated;
    private int skippedCorruptRecords;

    public TxWriteAheadLog(Path walDir) {
        this(walDir, DEFAULT_COMPACTION_RECORD_THRESHOLD, DEFAULT_COMPACTION_SIZE_BYTES);
    }

    TxWriteAheadLog(Path walDir, int compactionRecordThreshold, long compactionSizeBytes) {
        this.walDir = walDir.toAbsolutePath().normalize();
        this.walPath = this.walDir.resolve(WAL_FILE_NAME);
        this.compactTmpPath = this.walDir.resolve(COMPACT_TMP_NAME);
        this.compactionRecordThreshold = Math.max(1, compactionRecordThreshold);
        this.compactionSizeBytes = Math.max(1L, compactionSizeBytes);
    }

    public Path getWalFilePath() {
        return walPath;
    }

    public synchronized ReplayResult openAndReplay() throws IOException {
        Files.createDirectories(walDir);
        cleanupStaleTempFile();

        if (channel != null && channel.isOpen()) {
            channel.close();
            channel = null;
        }

        channel = FileChannel.open(
                walPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE);

        long originalSize = channel.size();
        byte[] raw = readAllBytes(channel, originalSize);

        List<TxWalRecord> records = new ArrayList<>();
        List<Long> recordEndOffsets = new ArrayList<>();
        long maxSeq = 0L;
        long lastValidEndOffset = 0L;
        int totalValidCount = 0;

        int pos = 0;
        while (pos < raw.length) {
            int nl = indexOfNewline(raw, pos);
            if (nl < 0) {
                // Incomplete trailing frame without newline terminator -> torn write
                break;
            }
            int lineEndExclusive = nl + 1;
            int contentEnd = nl;
            if (contentEnd > pos && raw[contentEnd - 1] == '\r') {
                contentEnd--;
            }
            TxWalRecord parsed = parseFrame(raw, pos, contentEnd);
            if (parsed != null) {
                records.add(parsed);
                recordEndOffsets.add((long) lineEndExclusive);
                lastValidEndOffset = lineEndExclusive;
                totalValidCount++;
                if (parsed.seq() > maxSeq) {
                    maxSeq = parsed.seq();
                }
            }
            pos = lineEndExclusive;
        }

        // Count invalid complete frames before lastValidEndOffset as interior corruption
        int interiorCorrupt = 0;
        int checkPos = 0;
        int validIdx = 0;
        while (checkPos < lastValidEndOffset) {
            int nl = indexOfNewline(raw, checkPos);
            if (nl < 0) {
                break;
            }
            long lineEndExclusive = nl + 1L;
            if (validIdx < recordEndOffsets.size() && recordEndOffsets.get(validIdx) == lineEndExclusive) {
                validIdx++;
            } else {
                interiorCorrupt++;
                log.error("Skipping corrupt interior 2PC WAL frame in {} at byte range [{}, {})",
                        walPath, checkPos, lineEndExclusive);
            }
            checkPos = (int) lineEndExclusive;
        }

        long tailTruncated = originalSize - lastValidEndOffset;
        if (tailTruncated > 0) {
            log.warn("Truncating {} corrupt/incomplete trailing byte(s) from 2PC WAL {}", tailTruncated, walPath);
            channel.truncate(lastValidEndOffset);
            channel.force(true);
        }
        channel.position(lastValidEndOffset);

        this.lastSequence = maxSeq;
        this.recordCount = totalValidCount;
        this.corruptedTailBytesTruncated = tailTruncated;
        this.skippedCorruptRecords = interiorCorrupt;

        return new ReplayResult(
                List.copyOf(records),
                maxSeq,
                lastValidEndOffset,
                tailTruncated,
                interiorCorrupt);
    }

    public synchronized TxWalRecord append(TxWalRecord.RecordType type, DistributedTransaction tx) throws IOException {
        ensureOpen();
        long seq = lastSequence + 1;
        TxWalRecord record = TxWalRecord.fromTransaction(seq, type, tx);
        byte[] frame = encodeFrame(record);
        writeFully(channel, frame);
        channel.force(true);
        lastSequence = seq;
        recordCount++;
        return record;
    }

    public synchronized WalStats compact(Collection<DistributedTransaction> retainedTransactions) throws IOException {
        ensureOpen();

        List<DistributedTransaction> ordered = new ArrayList<>(retainedTransactions);
        ordered.sort(Comparator.comparing(DistributedTransaction::getCreatedAt)
                .thenComparing(DistributedTransaction::getTxId));

        long nextSeq = lastSequence;
        try (FileChannel tmpChannel = FileChannel.open(
                compactTmpPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            for (DistributedTransaction tx : ordered) {
                nextSeq++;
                TxWalRecord snapshot = TxWalRecord.fromTransaction(nextSeq, TxWalRecord.RecordType.TX_SNAPSHOT, tx);
                writeFully(tmpChannel, encodeFrame(snapshot));
            }
            tmpChannel.force(true);
        } catch (IOException e) {
            try {
                Files.deleteIfExists(compactTmpPath);
            } catch (IOException ignored) {
            }
            throw e;
        }

        channel.close();
        channel = null;

        try {
            Files.move(compactTmpPath, walPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(compactTmpPath, walPath, StandardCopyOption.REPLACE_EXISTING);
        }

        fsyncDirectoryQuietly(walDir);

        channel = FileChannel.open(
                walPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE);
        channel.position(channel.size());

        this.lastSequence = nextSeq;
        this.recordCount = ordered.size();

        return stats();
    }

    public synchronized boolean shouldCompact() {
        return recordCount >= compactionRecordThreshold || currentFileSize() >= compactionSizeBytes;
    }

    public synchronized WalStats stats() {
        return new WalStats(
                true,
                walPath.toString(),
                currentFileSize(),
                recordCount,
                lastSequence,
                corruptedTailBytesTruncated,
                skippedCorruptRecords);
    }

    @Override
    public synchronized void close() {
        if (channel != null) {
            try {
                if (channel.isOpen()) {
                    channel.force(true);
                }
            } catch (IOException e) {
                log.debug("Failed syncing 2PC WAL {} on close: {}", walPath, e.getMessage());
            }
            try {
                channel.close();
            } catch (IOException e) {
                log.debug("Failed closing 2PC WAL {}: {}", walPath, e.getMessage());
            } finally {
                channel = null;
            }
        }
    }

    private void ensureOpen() throws IOException {
        if (channel == null || !channel.isOpen()) {
            Files.createDirectories(walDir);
            cleanupStaleTempFile();
            channel = FileChannel.open(
                    walPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
            channel.position(channel.size());
        }
    }

    private void cleanupStaleTempFile() {
        try {
            if (Files.deleteIfExists(compactTmpPath)) {
                log.warn("Removed stale 2PC WAL compaction temp file {}", compactTmpPath);
            }
        } catch (IOException e) {
            log.warn("Failed removing stale 2PC WAL temp file {}: {}", compactTmpPath, e.getMessage());
        }
    }

    private long currentFileSize() {
        try {
            if (channel != null && channel.isOpen()) {
                return channel.size();
            }
            if (Files.exists(walPath)) {
                return Files.size(walPath);
            }
        } catch (IOException ignored) {
        }
        return 0L;
    }

    private static byte[] readAllBytes(FileChannel ch, long size) throws IOException {
        if (size <= 0) {
            return new byte[0];
        }
        if (size > Integer.MAX_VALUE - 8) {
            throw new IOException("2PC WAL file exceeds maximum readable size: " + size + " bytes");
        }
        byte[] buf = new byte[(int) size];
        ByteBuffer bb = ByteBuffer.wrap(buf);
        ch.position(0);
        while (bb.hasRemaining()) {
            int n = ch.read(bb);
            if (n < 0) {
                break;
            }
        }
        return buf;
    }

    private static int indexOfNewline(byte[] data, int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private static byte[] encodeFrame(TxWalRecord record) throws IOException {
        String json = JsonSupport.MAPPER.writeValueAsString(record);
        String body = record.seq() + "|" + json;
        String crcHex = computeCrc32Hex(body.getBytes(StandardCharsets.UTF_8));
        return (crcHex + "|" + body + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static TxWalRecord parseFrame(byte[] raw, int start, int endExclusive) {
        if (endExclusive <= start) {
            return null;
        }
        int firstPipe = -1;
        for (int i = start; i < endExclusive; i++) {
            if (raw[i] == '|') {
                firstPipe = i;
                break;
            }
        }
        if (firstPipe <= start || firstPipe + 1 >= endExclusive) {
            return null;
        }
        String crcHex = new String(raw, start, firstPipe - start, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        if (crcHex.length() != 8) {
            return null;
        }
        int bodyStart = firstPipe + 1;
        int bodyLen = endExclusive - bodyStart;
        CRC32 crc = new CRC32();
        crc.update(raw, bodyStart, bodyLen);
        String expectedHex = String.format(Locale.ROOT, "%08x", crc.getValue());
        if (!expectedHex.equals(crcHex)) {
            return null;
        }

        int secondPipe = -1;
        for (int i = bodyStart; i < endExclusive; i++) {
            if (raw[i] == '|') {
                secondPipe = i;
                break;
            }
        }
        if (secondPipe <= bodyStart || secondPipe + 1 >= endExclusive) {
            return null;
        }
        long frameSeq;
        try {
            frameSeq = Long.parseLong(new String(raw, bodyStart, secondPipe - bodyStart, StandardCharsets.UTF_8));
        } catch (NumberFormatException e) {
            return null;
        }

        try {
            TxWalRecord rec = JsonSupport.MAPPER.readValue(raw, secondPipe + 1, endExclusive - (secondPipe + 1), TxWalRecord.class);
            if (rec == null || rec.seq() != frameSeq || rec.txId() == null || rec.txId().isBlank()) {
                return null;
            }
            return rec;
        } catch (Exception e) {
            return null;
        }
    }

    private static String computeCrc32Hex(byte[] bodyBytes) {
        CRC32 crc = new CRC32();
        crc.update(bodyBytes);
        return String.format(Locale.ROOT, "%08x", crc.getValue());
    }

    private static void writeFully(FileChannel ch, byte[] bytes) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        while (buf.hasRemaining()) {
            if (ch.write(buf) < 0) {
                throw new IOException("Unexpected negative write count while writing 2PC WAL frame");
            }
        }
    }

    private static void fsyncDirectoryQuietly(Path dir) {
        try (FileChannel dirChannel = FileChannel.open(dir, StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException ignored) {
            // Best-effort: some filesystems / OSes do not permit directory fsync
        }
    }
}
