package app.gsync;

final class SyncPolicy {
    enum Action { SAME, UPLOAD, DOWNLOAD, CONFLICT, HOLD, IGNORE }
    private SyncPolicy() {}

    /** Lower-case content fingerprints, null for a missing file. No timestamp comparisons. */
    static Action plan(String local, String remote, String last, boolean twoWay) {
        if (local == null && remote == null) return Action.IGNORE;
        if (local != null && local.equals(remote)) return Action.SAME;
        if (!twoWay) {
            if (local == null) return Action.IGNORE;
            if (remote == null) return Action.UPLOAD;
            return remote.equals(last) ? Action.UPLOAD : Action.CONFLICT;
        }
        if (local == null) return last == null ? Action.DOWNLOAD : Action.HOLD;
        if (remote == null) return last == null ? Action.UPLOAD : Action.HOLD;
        if (last == null) return Action.CONFLICT;
        if (local.equals(last)) return Action.DOWNLOAD;
        if (remote.equals(last)) return Action.UPLOAD;
        return Action.CONFLICT;
    }
}
