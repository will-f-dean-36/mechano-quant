package com.will.mechanoquant.batch;

/** Associate one segmentation source with its measurement target for batch processing. */
public final class PairedUnit {
    private final SegUnit segUnit;
    private final MeasUnit measUnit;

    /** Store a segmentation unit and its corresponding measurement unit. */
    public PairedUnit(SegUnit segUnit, MeasUnit measUnit) {
        this.segUnit = segUnit;
        this.measUnit = measUnit;
    }

    /** Return the source used to calculate the mask. */
    public SegUnit getSegUnit() {
        return segUnit;
    }

    /** Return the measurement target associated with that mask. */
    public MeasUnit getMeasUnit() {
        return measUnit;
    }
}
