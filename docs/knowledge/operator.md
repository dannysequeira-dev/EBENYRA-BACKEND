# Sportsbook operator reference

Source 02 D01, D05–D16, D20–D24; source 03 S01, S06–S14, S18–S22.

Manual-first synthetic workflow: provision book, policies and staff scopes; define sports, competition, participants and periods; create event and relationships; create market with immutable specifiers and settlement rule; calculate or approve manual price; validate margin and atomic batch; publish; revalidate current authority before placement; confirm official result and reconcile settlement. A required source becoming stale suspends dependent markets, not independent manual markets.

Event lifecycle, market availability, source health and official results are separate. Circle game is a restriction overlay, not suspension. Follow/lock and overrides require source, reason, expiry, actor and approval. MAIN profile is not main line; a new point line means new market identity. Never reprice historical tickets, alter balance or manipulate official results. Monitor pending tickets, exposure, protective holds, journal drift, source freshness and approvals; use scoped kill switches. Disputes/corrections preserve history. No commercial override of age, KYC, self-exclusion or hard caps. Initial straight/independent parlay subject to approved house rules. Wager ticker and master player views are proposed read/operations capabilities, not new financial owners.
