package com.eddyizm.tempus.viewmodel;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;
import androidx.lifecycle.ViewModel;

import java.util.Objects;

public class PlaybackViewModel extends ViewModel {

    public static final class State {
        public final String songId;
        public final boolean playing;

        public State(String songId, boolean playing) {
            this.songId = songId;
            this.playing = playing;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof State)) return false;
            State other = (State) o;
            return playing == other.playing && Objects.equals(songId, other.songId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(songId, playing);
        }
    }

    private final MutableLiveData<State> state = new MutableLiveData<>(new State(null, false));

    public LiveData<State> getPlaybackState() {
        return state;
    }

    public LiveData<String> getCurrentSongId() {
        return Transformations.map(state, s -> s == null ? null : s.songId);
    }

    public LiveData<Boolean> getIsPlaying() {
        return Transformations.map(state, s -> s != null && s.playing);
    }

    public void update(String songId, boolean playing) {
        State current = state.getValue();
        State next = new State(songId, playing);
        if (current == null || !current.equals(next)) {
            state.postValue(next);
        }
    }

    public void clear() {
        state.postValue(new State(null, false));
    }
}
