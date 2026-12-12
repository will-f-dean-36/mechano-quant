package com.will.mechanoquant.batch;

import java.io.File;

/**
 * Describe which channels and timepoints of a file series should be measured under an existing
 * mask.
 */
public final class MeasUnit {
    private final File source;
    private final int seriesIndex;
    private final int[] measChannelIndices;
    private final boolean allTimepoints;

    /** Save the measurement source, series, selected channels, and timepoint policy. */
    public MeasUnit(File source, int seriesIndex, int[] measChannelIndices, boolean allTimepoints) {
        this.source = source;
        this.seriesIndex = seriesIndex;
        this.measChannelIndices = measChannelIndices;
        this.allTimepoints = allTimepoints;
    }

    /** Return the measurement file. */
    public File getSource() {
        return source;
    }

    /** Return the zero-based series index. */
    public int getSeriesIndex() {
        return seriesIndex;
    }

    /** Return the selected measurement channel indices. */
    public int[] getMeasChannelIndices() {
        return measChannelIndices;
    }

    /** Check whether to plan measurements across every timepoint. */
    public boolean isAllTimepoints() {
        return allTimepoints;
    }
}
