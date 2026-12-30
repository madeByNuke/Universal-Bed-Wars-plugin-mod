package com.mbn.USPBWP;

public enum Difficulty {
    //        react aim  atk clutch pearl | aggr greed | fbJump fbFight(1/N) fbHunt fbCd | eatBelow gappleCap | trapOdds retreatBlock
    EASY  (450, 9.0, 5,  15, 35,   15, 40,    5, 900, 10, 300,    7.0, 1,   90,  0),
    NORMAL(200, 3.5, 3,  55, 70,   55, 25,   25, 300, 40, 160,   11.0, 3,   25, 25),
    HARD  (120, 2.0, 3,  85, 85,   80, 12,   45, 150, 60, 100,   14.0, 5,   14, 60),
    EXPERT( 50, 0.7, 3,  98, 95,  100,  0,   70,  70, 85,  60,   16.0, 7,    7, 90);

    public final int reactionMs, attackInterval, clutchPct, pearlPct, aggrPct, greedPct,
            fbJumpPct, fbFightOdds, fbHuntPct, fbCd, gappleCap, trapOdds, retreatBlockPct;
    public final double aimErrDeg, eatBelow;
    public static volatile Difficulty current = NORMAL;
    private static final java.util.Random R = new java.util.Random();

    Difficulty(int reactionMs, double aimErrDeg, int attackInterval, int clutchPct, int pearlPct,
               int aggrPct, int greedPct, int fbJumpPct, int fbFightOdds, int fbHuntPct, int fbCd,
               double eatBelow, int gappleCap, int trapOdds, int retreatBlockPct) {
        this.reactionMs = reactionMs; this.aimErrDeg = aimErrDeg; this.attackInterval = attackInterval;
        this.clutchPct = clutchPct; this.pearlPct = pearlPct; this.aggrPct = aggrPct; this.greedPct = greedPct;
        this.fbJumpPct = fbJumpPct; this.fbFightOdds = fbFightOdds; this.fbHuntPct = fbHuntPct; this.fbCd = fbCd;
        this.eatBelow = eatBelow; this.gappleCap = gappleCap; this.trapOdds = trapOdds; this.retreatBlockPct = retreatBlockPct;
    }

    public double aimError() { return Math.max(-aimErrDeg, Math.min(aimErrDeg, R.nextGaussian() * aimErrDeg * 0.5)); }
    public int reactionDelay() { return reactionMs + R.nextInt(reactionMs / 2 + 1); }

    /** Harder difficulty = more aggressive bots; easier = more greedy / defensive ones. */
    public TeamBot.Personality rollPersonality() {
        int r = R.nextInt(100);
        if (r < aggrPct) return TeamBot.Personality.AGGRESSIVE;
        if (r < aggrPct + greedPct) return TeamBot.Personality.GREEDY;
        return TeamBot.Personality.DEFENSIVE;
    }

    public static Difficulty of(String s) {
        try { return valueOf(s.trim().toUpperCase()); } catch (Exception e) { return null; }
    }
}