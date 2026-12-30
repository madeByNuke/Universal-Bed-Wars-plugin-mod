package com.mbn.USPBWP;

import java.util.List;

public class BlueRoute {

    public final String targetBedTeam;
    public final List<BlueNavigator.Node> path;
    public int currentIndex;

    public BlueRoute(String targetBedTeam, List<BlueNavigator.Node> path) {
        this.targetBedTeam = targetBedTeam;
        this.path = path;
        // path[0] is the shop we're already standing at, so start at the first waypoint.
        this.currentIndex = path.size() > 1 ? 1 : 0;
    }

    public boolean isFinished() {
        return currentIndex >= path.size();
    }

    public void advance() {
        currentIndex++;
    }

    public BlueNavigator.Node getCurrentNode() {
        return path.get(Math.min(currentIndex, path.size() - 1));
    }

    /** The node after the current one, or null if the current node is the last. */
    public BlueNavigator.Node peekNext() {
        return (currentIndex + 1 < path.size()) ? path.get(currentIndex + 1) : null;
    }
}