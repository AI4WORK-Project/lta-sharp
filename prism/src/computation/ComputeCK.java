package computation;

public class ComputeCK {
    // Probabilities
    static final double PR1 = 0.7;  // r1 success probability
    static final double PR2 = 0.8;  // r2 success probability
    static final double QR1 = 1 - PR1;  // r1 failure probability (0.3)
    static final double QR2 = 1 - PR2;  // r2 failure probability (0.2)

    // Step costs
    static final int BOTH_SUCCESS = 6;
    static final int ONE_SUCCESS = 5;
    static final int BOTH_FAIL = 4;

    static double firstAttempt() {
        // Both succeed (S1S2)
        double p_bothSuccess = PR1 * PR2;         // 0.56
        double e_bothSuccess = p_bothSuccess * BOTH_SUCCESS;  // 0.56 * 6 = 3.36

        // r1 succeeds, r2 fails (S1F2)
        double p_onlyR1 = PR1 * QR2;             // 0.14
        double e_onlyR1 = p_onlyR1 * ONE_SUCCESS;  // 0.14 * 5 = 0.7

        // r1 fails, r2 succeeds (F1S2)
        double p_onlyR2 = QR1 * PR2;             // 0.24
        double e_onlyR2 = p_onlyR2 * ONE_SUCCESS;  // 0.24 * 5 = 1.2

        // Both fail (F1F2)
        double p_bothFail = QR1 * QR2;           // 0.06
        double e_bothFail = p_bothFail * BOTH_FAIL;  // 0.06 * 4 = 0.24

        double E1 = e_bothSuccess + e_onlyR1 + e_onlyR2 + e_bothFail;  // 5.5

        System.out.println("First try probabilities and contributions:");
        System.out.printf("p_bothSuccess = %.3f, contribution = %.3f%n", p_bothSuccess, e_bothSuccess);
        System.out.printf("p_onlyR1 = %.3f, contribution = %.3f%n", p_onlyR1, e_onlyR1);
        System.out.printf("p_onlyR2 = %.3f, contribution = %.3f%n", p_onlyR2, e_onlyR2);
        System.out.printf("p_bothFail = %.3f, contribution = %.3f%n", p_bothFail, e_bothFail);
        System.out.printf("First try expected steps: %.3f%n", E1);

        return E1;
    }

    static double secondAttempt() {
        // From S1F2 path (r2 retries)
        double p_S1F2 = PR1 * QR2;  // 0.14
        int steps_S1F2 = ONE_SUCCESS;  // 5

        // r2 succeeds
        double p_success = p_S1F2 * PR2;  // 0.14 * 0.8 = 0.112
        int total_steps_success = steps_S1F2 + ONE_SUCCESS;  // 5 + 5 = 10
        double e_success = p_success * total_steps_success;  // 0.112 * 10 = 1.12

        // r2 fails
        double p_fail = p_S1F2 * QR2;  // 0.14 * 0.2 = 0.028
        int total_steps_fail = steps_S1F2 + BOTH_FAIL;  // 5 + 4 = 9
        double e_fail = p_fail * total_steps_fail;  // 0.028 * 9 = 0.252

        double E_S1F2 = e_success + e_fail;  // 1.372

        // From F1S2 path (r1 retries)
        double p_F1S2 = QR1 * PR2;  // 0.24
        int steps_F1S2 = ONE_SUCCESS;  // 5

        // r1 succeeds
        p_success = p_F1S2 * PR1;  // 0.24 * 0.7 = 0.168
        total_steps_success = steps_F1S2 + ONE_SUCCESS;  // 5 + 5 = 10
        e_success = p_success * total_steps_success;  // 0.168 * 10 = 1.68

        // r1 fails
        p_fail = p_F1S2 * QR1;  // 0.24 * 0.3 = 0.072
        total_steps_fail = steps_F1S2 + BOTH_FAIL;  // 5 + 4 = 9
        e_fail = p_fail * total_steps_fail;  // 0.072 * 9 = 0.648

        double E_F1S2 = e_success + e_fail;  // 2.328

        // From F1F2 path (both retry)
        double p_F1F2 = QR1 * QR2;  // 0.06
        int steps_F1F2 = BOTH_FAIL;  // 4

        // Both succeed
        double p_bothSuccess = p_F1F2 * PR1 * PR2;  // 0.06 * 0.7 * 0.8 = 0.0336
        int total_steps_bothSuccess = steps_F1F2 + BOTH_SUCCESS;  // 4 + 6 = 10
        double e_bothSuccess = p_bothSuccess * total_steps_bothSuccess;  // 0.0336 * 10 = 0.336

        // One succeeds, one fails
        double p_oneSuccess = p_F1F2 * (PR1 * QR2 + QR1 * PR2);  // 0.06 * (0.14 + 0.24) = 0.0228
        int total_steps_oneSuccess = steps_F1F2 + ONE_SUCCESS;  // 4 + 5 = 9
        double e_oneSuccess = p_oneSuccess * total_steps_oneSuccess;  // 0.0228 * 9 = 0.2052

        // Both fail
        double p_bothFail = p_F1F2 * QR1 * QR2;  // 0.06 * 0.3 * 0.2 = 0.0036
        int total_steps_bothFail = steps_F1F2 + BOTH_FAIL;  // 4 + 4 = 8
        double e_bothFail = p_bothFail * total_steps_bothFail;  // 0.0036 * 8 = 0.0288

        double E_F1F2 = e_bothSuccess + e_oneSuccess + e_bothFail;

        double E2 = E_S1F2 + E_F1S2 + E_F1F2;  // 4.27

        System.out.println("Second try components:");
        System.out.printf("E_S1F2 = %.3f%n", E_S1F2);
        System.out.printf("E_F1S2 = %.3f%n", E_F1S2);
        System.out.printf("E_F1F2 = %.3f%n", E_F1F2);
        System.out.printf("Second try expected steps: %.3f%n", E2);

        return E2;
    }

    static double thirdAttempt() {
        // From S1F2 - r2 third attempt
        double p_r2_failed_twice = PR1 * QR2 * QR2;  // 0.14 * 0.2 * 0.2 = 0.0056
        int prev_steps_S1F2 = ONE_SUCCESS + BOTH_FAIL;  // 5 + 4 = 9

        // r2 succeeds
        double p_success = p_r2_failed_twice * PR2;  // 0.0056 * 0.8 = 0.00448
        double e_success = p_success * (prev_steps_S1F2 + ONE_SUCCESS);  // 0.00448 * (9 + 5) = 0.3136

        // r2 fails
        double p_fail = p_r2_failed_twice * QR2;  // 0.0056 * 0.2 = 0.00112
        double e_fail = p_fail * (prev_steps_S1F2 + BOTH_FAIL);  // 0.00112 * (9 + 4) = 0.0728

        double E_S1F2 = e_success + e_fail;

        // From F1S2 - r1 third attempt
        double p_r1_failed_twice = QR1 * PR2 * QR1 * QR1;  // 0.24 * 0.3 * 0.3 = 0.0216
        int prev_steps_F1S2 = ONE_SUCCESS + BOTH_FAIL;  // 5 + 4 = 9

        // r1 succeeds
        p_success = p_r1_failed_twice * PR1;  // 0.0216 * 0.7 = 0.01512
        e_success = p_success * (prev_steps_F1S2 + ONE_SUCCESS);  // 0.01512 * (9 + 5) = 0.7056

        // r1 fails
        p_fail = p_r1_failed_twice * QR1;  // 0.0216 * 0.3 = 0.00648
        e_fail = p_fail * (prev_steps_F1S2 + BOTH_FAIL);  // 0.00648 * (9 + 4) = 0.2808

        double E_F1S2 = e_success + e_fail;

        // From F1F2 - both third attempt
        double p_both_failed_twice = QR1 * QR2 * QR1 * QR1 * QR2 * QR2;  // 0.000216
        int prev_steps_F1F2 = BOTH_FAIL + BOTH_FAIL;  // 4 + 4 = 8

        // Both succeed
        double p_bothSuccess = p_both_failed_twice * PR1 * PR2;  // 0.000216 * 0.7 * 0.8
        double e_bothSuccess = p_bothSuccess * (prev_steps_F1F2 + BOTH_SUCCESS);  // * (8 + 6)

        // One succeeds
        double p_oneSuccess = p_both_failed_twice * (PR1 * QR2 + QR1 * PR2);
        double e_oneSuccess = p_oneSuccess * (prev_steps_F1F2 + ONE_SUCCESS);  // * (8 + 5)

        // Both fail
        double p_bothFail = p_both_failed_twice * QR1 * QR2;
        double e_bothFail = p_bothFail * (prev_steps_F1F2 + BOTH_FAIL);  // * (8 + 4)

        double E_F1F2 = e_bothSuccess + e_oneSuccess + e_bothFail;

        double E3 = E_S1F2 + E_F1S2 + E_F1F2;  // 1.4214

        System.out.println("Third try components:");
        System.out.printf("E_S1F2 = %.3f%n", E_S1F2);
        System.out.printf("E_F1S2 = %.3f%n", E_F1S2);
        System.out.printf("E_F1F2 = %.3f%n", E_F1F2);
        System.out.printf("Third try expected steps: %.3f%n", E3);

        return E3;
    }

    public static void main(String[] args) {
        double E1 = firstAttempt();
        double E2 = secondAttempt();
        double E3 = thirdAttempt();

        System.out.println("=============================");
        System.out.printf("Total expected steps: %.4f%n", E1 + E2 + E3);  // 11.1914
    }
}