package com.ebenyra.pricingengine.dataaccess.price.mappers;

import com.ebenyra.pricingengine.dataaccess.price.entities.PolicyRow;
import com.ebenyra.pricingengine.dataaccess.price.entities.PriceBatchRow;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;

/** Between what the use cases answer and what is stored. */
public final class PriceRowMapper {

    private PriceRowMapper() {}

    public static PriceBatchRow row(PriceBatch batch) {
        return new PriceBatchRow(
                batch.marketId(),
                batch.profileId(),
                batch.version(),
                batch.generationId(),
                batch.rule(),
                batch.strategy(),
                batch.line(),
                batch.selections().stream()
                        .map(s -> new PriceBatchRow.SelectionRow(
                                s.key(), s.role(), s.net(), s.american(), s.decimal(), s.fairShare(), s.stated()))
                        .toList(),
                batch.overround(),
                batch.policyVersion(),
                batch.ladderVersion(),
                batch.marketRevision(),
                batch.eventId(),
                batch.eventRevision(),
                batch.modelId(),
                batch.modelVersion(),
                batch.artifactHash(),
                batch.source(),
                batch.quotedAt(),
                batch.calculatedAt(),
                batch.validUntil(),
                batch.referencedAt(),
                batch.calibration() == null
                        ? null
                        : new PriceBatchRow.CalibratedRow(
                                batch.calibration().mainMarketId(),
                                batch.calibration().mainVersion(),
                                batch.calibration().mainLine(),
                                batch.calibration().exponent(),
                                batch.calibration().modelShare(),
                                batch.calibration().targetShare(),
                                batch.calibration().overround()),
                batch.pricedEventRevision());
    }

    public static PriceBatch batch(PriceBatchRow row) {
        return new PriceBatch(
                row.marketId(),
                row.profileId(),
                row.version(),
                row.generationId(),
                row.rule(),
                row.strategy(),
                row.line(),
                row.selections().stream()
                        .map(s -> new PriceBatch.Selection(
                                s.key(), s.role(), s.net(), s.american(), s.decimal(), s.fairShare(), s.stated()))
                        .toList(),
                row.overround(),
                row.policyVersion(),
                row.ladderVersion(),
                row.marketRevision(),
                row.eventId(),
                row.eventRevision(),
                row.modelId(),
                row.modelVersion(),
                row.artifactHash(),
                row.source(),
                row.quotedAt(),
                row.calculatedAt(),
                row.validUntil(),
                row.referencedAt(),
                row.calibration() == null
                        ? null
                        : new PriceBatch.Calibrated(
                                row.calibration().mainMarketId(),
                                row.calibration().mainVersion(),
                                row.calibration().mainLine(),
                                row.calibration().exponent(),
                                row.calibration().modelShare(),
                                row.calibration().targetShare(),
                                row.calibration().overround()),
                row.pricedEventRevision());
    }

    public static PolicyRow row(PolicyView policy) {
        return new PolicyRow(
                policy.version(),
                policy.margin(),
                policy.minOverround(),
                policy.maxOverround(),
                policy.minFactor(),
                policy.maxFactor(),
                policy.maxMove(),
                policy.maxReferenceOverround(),
                policy.maxAgeSeconds(),
                policy.ladderVersion(),
                policy.rounding(),
                policy.maxLine(),
                policy.strategies(),
                policy.markets().stream()
                        .map(m -> new PolicyRow.MappingRow(
                                m.templateId(), m.templateRevision(), m.rule(), m.statisticCode()))
                        .toList(),
                policy.maxCalibrationShift());
    }

    public static PolicyView policy(PolicyRow row) {
        return new PolicyView(
                row.version(),
                row.margin(),
                row.minOverround(),
                row.maxOverround(),
                row.minFactor(),
                row.maxFactor(),
                row.maxMove(),
                row.maxReferenceOverround(),
                row.maxAgeSeconds(),
                row.ladderVersion(),
                row.rounding(),
                row.maxLine(),
                row.strategies(),
                row.markets().stream()
                        .map(m -> new PolicyView.Mapping(
                                m.templateId(), m.templateRevision(), m.rule(), m.statisticCode()))
                        .toList(),
                row.maxCalibrationShift());
    }
}
