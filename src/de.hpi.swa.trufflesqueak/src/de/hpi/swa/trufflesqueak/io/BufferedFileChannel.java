/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;

/**
 * A channel for the files of the FilePlugin that buffers small writes and keeps track of the file
 * position, like the stdio streams that the OpenSmalltalk VM uses on Unix. This avoids a system
 * call for every small write and for getting and setting the position. Buffered bytes are written
 * to the file when the buffer is full, before reading, when writing elsewhere, and on
 * {@link #flush()} and {@link #close()}.
 */
public final class BufferedFileChannel implements SeekableByteChannel {
    private static final int BUFFER_SIZE = 4096;

    private final SeekableByteChannel channel;
    private final boolean isWritable;
    private long position;
    /* The position of the underlying channel, -1 if unknown. */
    private long channelPosition;
    /* Bytes that still need to be written at bufferPosition. */
    private byte[] buffer;
    private int bufferLength;
    private long bufferPosition;

    private BufferedFileChannel(final SeekableByteChannel channel, final boolean isWritable, final long position) {
        this.channel = channel;
        this.isWritable = isWritable;
        this.position = channelPosition = position;
    }

    /**
     * Answers a buffered channel for the given channel. Answers the given channel itself if it has
     * no position, which is the case for named pipes and other files that cannot be sought. Such
     * files must not be buffered either, because a reader on the other end waits for the data.
     */
    public static SeekableByteChannel wrap(final SeekableByteChannel channel, final boolean isWritable) {
        final long position;
        try {
            position = channel.position();
        } catch (final IOException e) {
            return channel;
        }
        return new BufferedFileChannel(channel, isWritable, position);
    }

    /** Answers the underlying channel. Its position and size may be out of date. */
    public SeekableByteChannel getChannel() {
        return channel;
    }

    @Override
    public int read(final ByteBuffer dst) throws IOException {
        ensureOpen();
        flush();
        try {
            seekChannel(position);
            final int read = channel.read(dst);
            if (read > 0) {
                position += read;
                channelPosition += read;
            }
            return read;
        } catch (final IOException e) {
            channelPosition = -1;
            throw e;
        }
    }

    @Override
    public int write(final ByteBuffer src) throws IOException {
        ensureOpen();
        if (!isWritable) {
            throw new NonWritableChannelException();
        }
        final int length = src.remaining();
        if (length == 0) {
            return 0;
        }
        if (bufferLength > 0 && (position != bufferPosition + bufferLength || length > BUFFER_SIZE - bufferLength)) {
            flush();
        }
        if (length >= BUFFER_SIZE) {
            try {
                seekChannel(position);
                while (src.hasRemaining()) {
                    final int written = channel.write(src);
                    channelPosition += written;
                    position += written; // stays correct if a later write fails
                }
            } catch (final IOException e) {
                channelPosition = -1;
                throw e;
            }
        } else {
            if (buffer == null) {
                buffer = new byte[BUFFER_SIZE];
            }
            if (bufferLength == 0) {
                bufferPosition = position;
            }
            src.get(buffer, bufferLength, length);
            bufferLength += length;
            position += length;
        }
        return length;
    }

    @Override
    public long position() throws IOException {
        ensureOpen();
        return position;
    }

    @Override
    public SeekableByteChannel position(final long newPosition) throws IOException {
        ensureOpen();
        if (newPosition < 0) {
            throw new IllegalArgumentException();
        }
        position = newPosition;
        return this;
    }

    @Override
    public long size() throws IOException {
        ensureOpen();
        final long size = channel.size();
        return bufferLength > 0 ? Math.max(size, bufferPosition + bufferLength) : size;
    }

    @Override
    public SeekableByteChannel truncate(final long size) throws IOException {
        ensureOpen();
        if (!isWritable) {
            throw new NonWritableChannelException();
        }
        if (size < 0) {
            throw new IllegalArgumentException();
        }
        flush();
        channelPosition = -1;
        channel.truncate(size);
        position = Math.min(position, size);
        return this;
    }

    /** Writes buffered bytes to the file. */
    public void flush() throws IOException {
        if (bufferLength > 0) {
            try {
                seekChannel(bufferPosition);
                final ByteBuffer src = ByteBuffer.wrap(buffer, 0, bufferLength);
                while (src.hasRemaining()) {
                    channelPosition += channel.write(src);
                }
            } catch (final IOException e) {
                channelPosition = -1;
                throw e;
            } finally {
                bufferLength = 0;
            }
        }
    }

    @Override
    public boolean isOpen() {
        return channel.isOpen();
    }

    @Override
    public void close() throws IOException {
        if (channel.isOpen()) {
            try {
                flush();
            } finally {
                buffer = null; // closed channels can stay reachable from their handles
                channel.close();
            }
        }
    }

    private void seekChannel(final long newPosition) throws IOException {
        if (channelPosition != newPosition) {
            channel.position(newPosition);
            channelPosition = newPosition;
        }
    }

    private void ensureOpen() throws ClosedChannelException {
        if (!channel.isOpen()) {
            throw new ClosedChannelException();
        }
    }
}
