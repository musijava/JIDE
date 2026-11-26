package com.jide.app.project;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class EditorResumeState {
    private static final int LEGACY_FORMAT = 0x4A455231; // JER1
    private static final int FORMAT_WITH_SAVE_DEFERRAL = 0x4A455232; // JER2
    private static final int FORMAT = 0x4A455233; // JER3
    private static final int BUFFER_SIZE = 8192;
    public static final int MAX_HISTORY_FRAMES = 100;

    public final String project;
    public final String token;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public EditorResumeState(String project, String token) {
        this.project = Objects.requireNonNull(project);
        this.token = Objects.requireNonNull(token);
    }

    public static final class Entry {
        public final String text;
        public final String diskFingerprint;
        public final boolean dirty;
        public final History history;

        private Entry(String text, String diskFingerprint, boolean dirty, History history) {
            this.text = Objects.requireNonNull(text);
            this.diskFingerprint = diskFingerprint;
            this.dirty = dirty;
            this.history = history;
        }
    }

    public static final class History {
        public final List<Frame> undo, redo;

        public History(List<Frame> undo, List<Frame> redo) {
            this.undo = Collections.unmodifiableList(new ArrayList<>(undo));
            this.redo = Collections.unmodifiableList(new ArrayList<>(redo));
        }
    }

    public static final class Frame {
        public final List<String> lines;
        public final int curLine, curCol, anchorLine, anchorCol, scrollX, scrollY;

        public Frame(List<String> lines, int curLine, int curCol, int anchorLine, int anchorCol,
                     int scrollX, int scrollY) {
            if (lines.isEmpty() || curLine < 0 || curCol < 0 || anchorLine < 0 || anchorCol < 0)
                throw new IllegalArgumentException("Invalid editor history frame");
            this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
            this.curLine = curLine;
            this.curCol = curCol;
            this.anchorLine = anchorLine;
            this.anchorCol = anchorCol;
            this.scrollX = scrollX;
            this.scrollY = scrollY;
        }
    }

    public void put(String path, String text, String diskFingerprint, boolean dirty) {
        put(path, text, diskFingerprint, dirty, null);
    }

    public void put(String path, String text, String diskFingerprint, boolean dirty, History history) {
        entries.put(Objects.requireNonNull(path), new Entry(text, diskFingerprint, dirty, history));
    }

    public Entry get(String path) {
        return entries.get(path);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public void write(OutputStream stream) throws IOException {
        DataOutputStream output = new DataOutputStream(new BufferedOutputStream(stream));
        byte[] buffer = new byte[BUFFER_SIZE];
        output.writeInt(FORMAT);
        writeString(output, project, buffer);
        writeString(output, token, buffer);
        output.writeInt(entries.size());
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
            Entry entry = item.getValue();
            writeString(output, item.getKey(), buffer);
            output.writeBoolean(entry.dirty);
            output.writeBoolean(entry.diskFingerprint != null);
            if (entry.diskFingerprint != null) writeString(output, entry.diskFingerprint, buffer);
            writeString(output, entry.text, buffer);
            output.writeBoolean(entry.history != null);
            if (entry.history != null) writeHistory(output, entry.history, buffer);
        }
        output.flush();
    }

    public static EditorResumeState read(InputStream stream) throws IOException {
        DataInputStream input = new DataInputStream(new BufferedInputStream(stream));
        int format = input.readInt();
        if (format != FORMAT && format != FORMAT_WITH_SAVE_DEFERRAL && format != LEGACY_FORMAT)
            throw new IOException("Invalid editor snapshot format");
        byte[] buffer = new byte[BUFFER_SIZE];
        EditorResumeState state = new EditorResumeState(readString(input, buffer), readString(input, buffer));
        int count = input.readInt();
        if (count < 0) throw new IOException("Invalid editor snapshot entry count");
        for (int index = 0; index < count; index++) {
            String path = readString(input, buffer);
            if (state.entries.containsKey(path)) throw new IOException("Duplicate editor snapshot path");
            boolean dirty = input.readBoolean();
            String fingerprint = input.readBoolean() ? readString(input, buffer) : null;
            String text = readString(input, buffer);
            // 已移除的按页签延迟保存标记仍要读出，以保持格式兼容。
            // The removed per-tab save deferral flag is still read to keep the format compatible.
            if (format == FORMAT_WITH_SAVE_DEFERRAL) input.readBoolean();
            History history = format != LEGACY_FORMAT && input.readBoolean() ? readHistory(input, buffer) : null;
            state.put(path, text, fingerprint, dirty, history);
        }
        return state;
    }

    /**
     * 两个栈共享的行只存一次。编辑通常只会替换少数几行。
     * Store shared lines once across both stacks. Edits usually replace only a few lines.
     */
    private static void writeHistory(DataOutputStream output, History history, byte[] buffer) throws IOException {
        Map<String, Integer> lineIds = new LinkedHashMap<>();
        collectLines(history.undo, lineIds);
        collectLines(history.redo, lineIds);
        output.writeInt(lineIds.size());
        for (String line : lineIds.keySet()) writeString(output, line, buffer);
        writeFrames(output, history.undo, lineIds);
        writeFrames(output, history.redo, lineIds);
    }

    private static void collectLines(List<Frame> frames, Map<String, Integer> lineIds) {
        for (Frame frame : frames)
            for (String line : frame.lines)
                if (!lineIds.containsKey(line)) lineIds.put(line, lineIds.size());
    }

    private static void writeFrames(DataOutputStream output, List<Frame> frames, Map<String, Integer> lineIds)
            throws IOException {
        output.writeInt(frames.size());
        for (Frame frame : frames) {
            output.writeInt(frame.curLine);
            output.writeInt(frame.curCol);
            output.writeInt(frame.anchorLine);
            output.writeInt(frame.anchorCol);
            output.writeInt(frame.scrollX);
            output.writeInt(frame.scrollY);
            output.writeInt(frame.lines.size());
            for (String line : frame.lines) output.writeInt(lineIds.get(line));
        }
    }

    private static History readHistory(DataInputStream input, byte[] buffer) throws IOException {
        int count = input.readInt();
        if (count < 0) throw new IOException("Invalid editor history line count");
        List<String> lines = new ArrayList<>();
        for (int index = 0; index < count; index++) lines.add(readString(input, buffer));
        return new History(readFrames(input, lines), readFrames(input, lines));
    }

    private static List<Frame> readFrames(DataInputStream input, List<String> lines) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > MAX_HISTORY_FRAMES) throw new IOException("Invalid editor history frame count");
        List<Frame> frames = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int curLine = input.readInt(), curCol = input.readInt();
            int anchorLine = input.readInt(), anchorCol = input.readInt();
            int scrollX = input.readInt(), scrollY = input.readInt();
            int lineCount = input.readInt();
            if (lineCount < 1 || curLine < 0 || curCol < 0 || anchorLine < 0 || anchorCol < 0)
                throw new IOException("Invalid editor history frame");
            List<String> frameLines = new ArrayList<>();
            for (int line = 0; line < lineCount; line++) {
                int id = input.readInt();
                if (id < 0 || id >= lines.size()) throw new IOException("Invalid editor history line");
                frameLines.add(lines.get(id));
            }
            frames.add(new Frame(frameLines, curLine, curCol, anchorLine, anchorCol, scrollX, scrollY));
        }
        return frames;
    }

    /**
     * 按 UTF-16 编码单元原样持久化，分块处理，使每个文件只需一个小 I/O 缓冲区。
     * Persist exact UTF-16 code units, in chunks so each file needs only one small I/O buffer.
     */
    private static void writeString(DataOutputStream output, String value, byte[] buffer) throws IOException {
        output.writeInt(value.length());
        for (int offset = 0; offset < value.length();) {
            int count = Math.min(value.length() - offset, buffer.length / 2);
            for (int index = 0; index < count; index++) {
                char unit = value.charAt(offset + index);
                buffer[index * 2] = (byte) (unit >>> 8);
                buffer[index * 2 + 1] = (byte) unit;
            }
            output.write(buffer, 0, count * 2);
            offset += count;
        }
    }

    private static String readString(DataInputStream input, byte[] buffer) throws IOException {
        int remaining = input.readInt();
        if (remaining < 0) throw new IOException("Invalid editor snapshot string length");
        // 只随数据到达而增长，因此非法的长度值不会触发大块分配。
        // Grow only as data arrives, so an invalid length cannot trigger a large allocation.
        StringBuilder value = new StringBuilder();
        while (remaining > 0) {
            int count = Math.min(remaining, buffer.length / 2);
            input.readFully(buffer, 0, count * 2);
            for (int index = 0; index < count; index++) {
                int high = buffer[index * 2] & 0xff;
                int low = buffer[index * 2 + 1] & 0xff;
                value.append((char) ((high << 8) | low));
            }
            remaining -= count;
        }
        return value.toString();
    }
}
