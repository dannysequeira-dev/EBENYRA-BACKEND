# Spec 011 acceptance traceability

State of the closure of 2026-12-28 (classification, line role, card summaries, single-market price, freshness) and of the
main-line correction of 2026-12-29, which `PricingEngineIT.theMainLineIsTheOneTradingPublished…` and
`ExperienceQueryIT.onlyTheAssignmentOfItsFamilyAndProfile…` cover. The
focused suite (catalog end to end, unit and architecture tests) passed on that content, and the gateway modules passed
before the review fixes, which did not touch them; both sandbox drills (`scripts/catalog-smoke.sh`, `scripts/check-facts-drill.sh`) passed at 589603e, the
last commit that changed what they exercise apart from the live gateway. The full Local Quality and Image gates are
reported with the commit they ran on. Synthetic sandbox only.

`IT` names are classes of `tests/catalog-e2e`. **Proven** means that a test asserts the case; **partial** names what no
test asserts.

| Case | Result | Evidence | Not asserted |
|---|---|---|---|
| A01 conversions | Partial | `PricingMathTest.americanDecimalAndExactFormsAreOnePrice`, `theLadderRoundsDownOrToTheNearerStepAndNeverClamps` | Seeded property tests of conversion beyond the ladder's own steps. |
| A02 margin, push, quarter | Proven | `PricingMathTest` (two-way, three-way after rounding, limits exactly met and just missed, push, quarter) | The contract's d=2 quarter example by name. |
| A03 one distribution | Proven | `PricingMathTest.theSameDistributionGivesConsistentDerivativesForRandomDistributions`, `CalibrationTest`, `PricingEngineIT.oneModelPricesAFamily…`, `theTwoSidesOfOneSpread…` | Draw-no-bet and double chance over HTTP. |
| A04 manual batch, one side, races | Partial | `PricingEngineIT.aOneSideChange…`, `aTraderInstructionIsCalculatedOnce…`, `commandsThatRaceForTheSameMarkets…`, `aStaleRevision…`, `instructionsAndPublicationsThatRaceLeaveOneWholeAndNewestOffer` | That the raced calls overlapped (no barrier); a partial batch (each raced command has one market); the code given to a loser; one idempotency key used at once; races with a main-line move or a suspension. |
| A05 move of the main line | Proven | `MarketCatalogIT.equalNumbersAreOneMarketAndOtherLinesAreOthers`, `PricingEngineIT.theMainLineMovesOnlyWhenItsTargetIsPublished…` | |
| A06 partner, adapters, locks | Partial | `SportsFeedAdapterIT`, `PricingEngineIT.aRuleFollowsItsSource…`, `aDegradedFeed…` | Partner and trader as separate clients through to a live socket in one run. |
| A07 game and player props | Proven | `PricingEngineIT.theFirstSideToScoreInAnInterval…`, `aGamePropositionIsPricedByHand…`, `aPlayerPropositionIsPricedByHand…` | |
| A08 live counts and lists | Partial | `ExperienceQueryIT.navigationNamesOnlyWhatIsOffered…`, `theListNarrows…`, `GameWorkflowIT.liveNowFollows…` | A live navigation subscriber while another league is selected. |
| A09 off board, terminal states | Proven | `MarketPublicationIT`, `EventBoardTest`, `ExperienceQueryIT.aConnectedClientSeesABoardChangeAndItsRemoval…`, `PricingEngineIT.aNewerPriceLocksOnly…` | |
| A10 live frames and cursors | Partial | `ExperienceQueryIT.theLogTells…`, `aClientThatComesBackAfterTheGatewayRestarts…`, `aWatcherOfAnEventIsToldItsPrices…`, `lateAndRepeatedFactsNeverTakeAConnectedClientBack…`, `aClientConnectedWhileTheViewRestarts…`, `LiveServiceTest`, `WebSocketGatewayTest.aClientThatTakesNothingIsEnded…` | A client receiving a duplicated, reordered or missing frame; the slow client coming back and its close code; reading again after `RESNAPSHOT_REQUIRED`; gateway and view as separate processes. |
| A11 scopes and sessions | Proven | `ApiGatewayTest`, `WebSocketGatewayTest`, `ExperienceQueryIT.aTicketIsUsedOnce…`, `onlyALiveStaffSession…`, `aPlayerSeesOnly…`, `SportsFeedAdapterIT.anotherIdentityBook…` | Loss of `trading:ticker` on an open socket. |
| A12 outbox and inbox faults | Proven | `PricingEngineIT.aFactThatCannotBeWritten…`, `OutboxCutoverIT`, `MarketPublicationIT.aRecordThatCannotBeApplied…` | |
| A13 restore and rebuild | Proven for the drilled cases | `MarketPublicationIT` rebuild tests, `scripts/catalog-smoke.sh`, `scripts/check-facts-drill.sh` | Restore of S07, S10 or S12 with facts waiting; S13 operator steps after a restore. |
| A14 bounds and operation | Partial | Gateway and socket bound tests, a client that takes nothing is ended, `deploy/observability/alerts.test.yml` | That the configured send limit is what ends a slow client; alerts other than the two trading ones seen to fire. |
| A15 images and gates | Pending | | Both gates on the final commit. |
| A16 generated families | Proven | `PricingEngineIT.theLinesOfAConfiguredFamilyAreMade…`, `FamilyConfigTest.linesStandAroundTheMainLineInItsSteps` | |
| A17 recalculation in one generation | Proven | `PricingEngineIT.linesAroundAMainLineArePricedFromItAndMoveWithIt`, `CalibrationTest.newOddsOnTheMainLineMove…` | |
| A18 refusal, nothing invented | Proven | `PricingEngineIT.aRefusedFamilyWritesNoPrice…`, `FamilyPricingTest`, `CalibrationTest.aModelThatDisagrees…` | |
| A19 families under controls | Proven | `PricingEngineIT.theLinesOfAConfiguredFamily…`, `aTradingSuspension…`, `aRuleFollows…`, `aGeneratedFamilyIsToldLiveThroughAMainLineMoveAShrinkingAndACancellation` (sporting cancellation: removed from reads, lines not available, the event stays off) | A late or repeated provider update after the cancellation; the final state and cause of each offer in S14. |
| A20 enabled, disabled, counts | Proven | `FamilyConfigTest`, `PricingEngineIT.aTraderVersionsTheConfigurationOfAFamily`, `theLinesOfAConfiguredFamily…` (disable) | |
| A21 golden values and limits | Proven | `CalibrationTest`, `FamilyPricingTest` (including limits on a derived line) | |
| A22 coherent family, membership | Proven | `PricingEngineIT.aGenerationIsOfferedAsAWhole…`, `aGeneratedFamilyIsToldLiveThrough…` (real broker and socket: move and shrink, no frame with two calculations or two primary lines open), `ExperienceQueryIT.aViewBetweenTwoCalculations…`, `marketsAreGroupedBySportAndTemplate…`, `aLineThatWasAlreadyDownWhenANewerCalculationLeftItOut…` | The event card inside a live frame (the card is read over HTTP after the move and shrink). |
| A23 provider moves to an unmapped line | Proven | `PricingEngineIT.aFamilyFollowsTheMainLineOfItsProvider…` | |
| A24 scheduled to live | Proven | `PricingEngineIT.aPriceMadeBeforeTheFixtureWentLive…`, `theAlternatesOfALiveFixtureComeBack…` | |
