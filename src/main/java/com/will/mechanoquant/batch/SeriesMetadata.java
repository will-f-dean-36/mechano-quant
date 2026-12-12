package com.will.mechanoquant.batch;

/** Store the spatial size and the number of channels and timepoints for one Bio-Formats series. */
public final class SeriesMetadata {
    private final int sizeX;
    private final int sizeY;
    private final int sizeC;
    private final int sizeT;

    /** Capture plane width and height and the channel and timepoint counts. */
    public SeriesMetadata(int sizeX, int sizeY, int sizeC, int sizeT) {
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeC = sizeC;
        this.sizeT = sizeT;
    }

    /** Return the plane width in pixels. */
    public int getSizeX() {
        return sizeX;
    }

    /** Return the plane height in pixels. */
    public int getSizeY() {
        return sizeY;
    }

    /** Return the number of channels. */
    public int getSizeC() {
        return sizeC;
    }

    /** Return the number of timepoints. */
    public int getSizeT() {
        return sizeT;
    }
}
