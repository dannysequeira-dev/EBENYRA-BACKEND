package com.ebenyra.experiencequery.domain;

/** What the line of a market is within its family, whatever the market is classified as. */
public enum LineRole {
    /** A line whose own price was stated, not derived from another line. */
    PRIMARY,
    /** A line calculated from a main line, which the publication names. */
    DERIVED,
    /** A market without a line, or a line that the current publication of the book no longer covers. */
    NOT_APPLICABLE
}
