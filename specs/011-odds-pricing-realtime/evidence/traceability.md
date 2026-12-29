# Spec 011 acceptance traceability

State of the review fixes of 2026-12-28. The focused suite (catalog end to end, unit and architecture tests) passed on
that content; both sandbox drills (`scripts/catalog-smoke.sh`, `scripts/check-facts-drill.sh`) passed at 589603e, the
last commit that changed what they exercise apart from the live gateway. The full Local Quality and Image gates are
reported with the commit they ran on. Synthetic sandbox only.

`IT` names are classes of `tests/catalog-e2e`. **Proven** means that a test asserts the case; **partial** names what no
test asserts.

| Case | Result | Evidence | Not asserted |
|---|---|---|---|
| A01 conversions | Partial | `PricingMathTest.americanDecimalAndExactFormsAreOnePrice`, `theLadderRoundsDownOrToTheNearerStepAndNeverClamps` | Seeded property tests of conversion beyond the ladder's own steps. |
| A02 margin, push, quarter | Proven | `PricingMathTest` (two-way, three-way after rounding, limits exactly met and just missed, push, quarter) | The contract's d=2 quarter example by name. |
| A03 one distribution | Proven | `PricingMathTest.theSameDistributionGivesConsistentDerivativesForRandomDistributions`, `CalibrationTest`, `PricingEngineIT.oneModelPricesAFamily…`, `theTwoSidesOfOneSpread…` | Draw-no-bet and double chance over HTTP. |
| A04 manual batch, one side, races | Partial | `PricingEngineIT.aOneSideChange…`, `aTraderInstructionIsCalculatedOnce…`, `commandsThatRaceForTheSameMarkets…`, `aStaleRevision…` | A race of two publications or two instructions. |
| A05 move of the main line | Proven | `MarketCatalogIT.equalNumbersAreOneMarketAndOtherLinesAreOthers`, `PricingEngineIT.theMainLineMovesOnlyWhenItsTargetIsPublished…` | |
| A06 partner, adapters, locks | Partial | `SportsFeedAdapterIT`, `PricingEngineIT.aRuleFollowsItsSource…`, `aDegradedFeed…` | Partner and trader as separate clients through to a live socket in one run. |
| A07 game and player props | Proven | `PricingEngineIT.theFirstSideToScoreInAnInterval…`, `aGamePropositionIsPricedByHand…`, `aPlayerPropositionIsPricedByHand…` | |
| A08 live counts and lists | Partial | `ExperienceQueryIT.navigationNamesOnlyWhatIsOffered…`, `theListNarrows…`, `GameWorkflowIT.liveNowFollows…` | A live navigation subscriber while another league is selected. |
| A09 off board, terminal states | Proven | `MarketPublicationIT`, `EventBoardTest`, `ExperienceQueryIT.aConnectedClientSeesABoardChangeAndItsRemoval…`, `PricingEngineIT.aNewerPriceLocksOnly…` | |
| A10 live frames and cursors | Partial | `ExperienceQueryIT.theLogTells…`, `aClientThatComesBackAfterTheGatewayRestarts…`, `aWatcherOfAnEventIsToldItsPrices…`, `LiveServiceTest` | Duplicate or reordered frames at a client; a slow consumer; a restart of S35 with a client connected. |
| A11 scopes and sessions | Proven | `ApiGatewayTest`, `WebSocketGatewayTest`, `ExperienceQueryIT.aTicketIsUsedOnce…`, `onlyALiveStaffSession…`, `aPlayerSeesOnly…`, `SportsFeedAdapterIT.anotherIdentityBook…` | Loss of `trading:ticker` on an open socket. |
| A12 outbox and inbox faults | Proven | `PricingEngineIT.aFactThatCannotBeWritten…`, `OutboxCutoverIT`, `MarketPublicationIT.aRecordThatCannotBeApplied…` | |
| A13 restore and rebuild | Proven for the drilled cases | `MarketPublicationIT` rebuild tests, `scripts/catalog-smoke.sh`, `scripts/check-facts-drill.sh` | Restore of S07, S10 or S12 with facts waiting; S13 operator steps after a restore. |
| A14 bounds and operation | Partial | Gateway and socket bound tests, `deploy/observability/alerts.test.yml` | A slow consumer; alerts other than the two trading ones seen to fire. |
| A15 images and gates | Pending | | Both gates on the final commit. |
| A16 generated families | Proven | `PricingEngineIT.theLinesOfAConfiguredFamilyAreMade…`, `FamilyConfigTest.linesStandAroundTheMainLineInItsSteps` | |
| A17 recalculation in one generation | Proven | `PricingEngineIT.linesAroundAMainLineArePricedFromItAndMoveWithIt`, `CalibrationTest.newOddsOnTheMainLineMove…` | |
| A18 refusal, nothing invented | Proven | `PricingEngineIT.aRefusedFamilyWritesNoPrice…`, `FamilyPricingTest`, `CalibrationTest.aModelThatDisagrees…` | |
| A19 families under controls | Partial | `PricingEngineIT.theLinesOfAConfiguredFamily…`, `aTradingSuspension…`, `aRuleFollows…` | Sporting cancellation of an event with a generated family. |
| A20 enabled, disabled, counts | Proven | `FamilyConfigTest`, `PricingEngineIT.aTraderVersionsTheConfigurationOfAFamily`, `theLinesOfAConfiguredFamily…` (disable) | |
| A21 golden values and limits | Proven | `CalibrationTest`, `FamilyPricingTest` (including limits on a derived line) | |
| A22 coherent family, membership | Proven | `PricingEngineIT.aGenerationIsOfferedAsAWhole…`, `ExperienceQueryIT.aViewBetweenTwoCalculations…`, `marketsAreGroupedBySportAndTemplate…` | |
| A23 provider moves to an unmapped line | Proven | `PricingEngineIT.aFamilyFollowsTheMainLineOfItsProvider…` | |
| A24 scheduled to live | Proven | `PricingEngineIT.aPriceMadeBeforeTheFixtureWentLive…`, `theAlternatesOfALiveFixtureComeBack…` | |
