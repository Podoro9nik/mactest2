package app.chiikawizator

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in verification of the packaged credentials; never generates or purchases. */
@RunWith(AndroidJUnit4::class)
class ReadOnlyAccountTest {
    @Test fun packagedAccountReturnsAnAvailableCreditBalance() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveAccount") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val balance = PolzaClient(PolzaCredentials.apiKey(context)).balance()
        // The account's private numeric balance must not enter test reports.
        assertTrue("An available, nonnegative account balance is required", balance.isFinite() && balance >= 0.0)
        val quote = PolzaClient(PolzaCredentials.apiKey(context)).quote("2K")
        assertTrue("A fixed positive RUB quote is required", quote.rub.isFinite() && quote.rub > 0.0)
        assertTrue("The quote must select a provider", quote.provider.isNotBlank())
    }
}
