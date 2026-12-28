public final class Score {
    public static int advance(int steps, int score) {
        while (steps > 0) {
            score = score + 3;
            steps = steps - 1;
        }
        return score;
    }
}
