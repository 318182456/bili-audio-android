package com.biliaudio.app;

import java.util.ArrayList;
import java.util.List;

final class EpisodePlan {
    record Target(AudioLibrary.Part part, int number) {}

    static List<Target> from(List<AudioLibrary.Part> parts, AudioLibrary.Part current, int episode) {
        List<Target> result = new ArrayList<>(3);
        int index = parts.indexOf(current);
        if (index < 0 || episode < current.first() || episode > current.last() || episode <= 0) return result;
        for (; index < parts.size() && result.size() < 3; index++) {
            AudioLibrary.Part part = parts.get(index);
            for (int n = episode; n <= part.last() && result.size() < 3; n++) {
                result.add(new Target(part, n));
            }
            if (index + 1 < parts.size()) episode = parts.get(index + 1).first();
        }
        return result;
    }
}
