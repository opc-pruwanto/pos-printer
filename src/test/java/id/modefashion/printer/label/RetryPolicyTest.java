package id.modefashion.printer.label;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class RetryPolicyTest {

  @Test
  public void defaultsHaveTwoRetriesAndExpectedBackoffs() throws Exception {
    List<Long> recorded = new ArrayList<Long>();
    RetryPolicy policy = RetryPolicy.defaults(recorded::add);

    assertEquals(2, policy.maxRetries());
    assertEquals(3, policy.maxAttempts());
    assertEquals(500L, policy.backoffMillisForRetry(0));
    assertEquals(1500L, policy.backoffMillisForRetry(1));
    // Further indices clamp to the last configured backoff.
    assertEquals(1500L, policy.backoffMillisForRetry(2));

    policy.sleepBeforeRetry(0);
    policy.sleepBeforeRetry(1);
    assertEquals(Arrays.asList(500L, 1500L), recorded);
  }

  @Test
  public void noRetryAllowsSingleAttemptOnly() {
    RetryPolicy policy = RetryPolicy.noRetry();
    assertEquals(0, policy.maxRetries());
    assertEquals(1, policy.maxAttempts());
    assertEquals(0L, policy.backoffMillisForRetry(0));
  }

  @Test
  public void singleBackoffEntryReusedAcrossRetries() throws Exception {
    List<Long> recorded = new ArrayList<Long>();
    RetryPolicy policy = new RetryPolicy(3, new long[] {250L}, recorded::add);

    assertEquals(3, policy.maxRetries());
    assertEquals(4, policy.maxAttempts());
    policy.sleepBeforeRetry(0);
    policy.sleepBeforeRetry(1);
    policy.sleepBeforeRetry(2);
    assertEquals(Arrays.asList(250L, 250L, 250L), recorded);
  }

  @Test
  public void emptyBackoffArrayGivesZeroDelay() throws Exception {
    List<Long> recorded = new ArrayList<Long>();
    RetryPolicy policy = new RetryPolicy(2, new long[0], recorded::add);

    policy.sleepBeforeRetry(0);
    policy.sleepBeforeRetry(1);
    assertEquals(Arrays.asList(0L, 0L), recorded);
  }

  @Test
  public void validatesConstructorArguments() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new RetryPolicy(-1, new long[] {100L}, millis -> {}));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RetryPolicy(1, new long[] {100L}, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RetryPolicy(1, (long[]) null, millis -> {}));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RetryPolicy(1, new long[] {-5L}, millis -> {}));
    assertThrows(
        IllegalArgumentException.class,
        () -> RetryPolicy.defaults().backoffMillisForRetry(-1));
  }
}
