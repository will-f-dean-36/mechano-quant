package com.will.mechanoquant.batch;

/**
 * Identify a measurement frame by its zero-based channel and timepoint coordinates within a
 * series.
 */
public final class FrameSpec {
    private final int channelIndex;
    private final int timeIndex;

    /** Store the channel and timepoint to read. */
    public FrameSpec(int channelIndex, int timeIndex) {
        this.channelIndex = channelIndex;
        this.timeIndex = timeIndex;
    }

    /** Return the zero-based channel. */
    public int getChannelIndex() {
        return channelIndex;
    }

    /** Return the zero-based timepoint. */
    public int getTimeIndex() {
        return timeIndex;
    }
}
