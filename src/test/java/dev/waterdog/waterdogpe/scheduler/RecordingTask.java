package dev.waterdog.waterdogpe.scheduler;

import java.util.ArrayList;
import java.util.List;

final class RecordingTask extends Task {
    final List<Integer> runs = new ArrayList<>();
    int cancels;

    @Override
    public void onRun(int currentTick) {
        this.runs.add(currentTick);
    }

    @Override
    public void onCancel() {
        this.cancels++;
    }
}
