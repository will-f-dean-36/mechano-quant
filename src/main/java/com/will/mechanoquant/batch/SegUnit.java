package com.will.mechanoquant.batch;

import java.io.File;

/** Identify the file, series, and channel that supply a field for segmentation. */
public final class SegUnit {
    private final File source;
    private final int seriesIndex;
    private final int segChannelIndex;

    /** Capture the source and zero-based series and channel indices. */
    public SegUnit(File source, int seriesIndex, int segChannelIndex) {
        this.source = source;
        this.seriesIndex = seriesIndex;
        this.segChannelIndex = segChannelIndex;
    }

    /** Return the source file. */
    public File getSource() {
        return source;
    }

    /** Return the zero-based series index. */
    public int getSeriesIndex() {
        return seriesIndex;
    }

    /** Return the zero-based segmentation channel. */
    public int getSegChannelIndex() {
        return segChannelIndex;
    }
}
