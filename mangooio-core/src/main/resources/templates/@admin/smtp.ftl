<#import "layout.ftl" as layout>
<@layout.page title="SMTP" active="smtp" subtitle="Send one test message through the configured server">
<section>
    <h2 class="section-title">Server</h2>
    <article class="features">
        <ul class="feature-settings">
            <li class="tone-value"><span class="dot" aria-hidden="true"></span><span class="feature-label">Server</span><span class="feature-value" title="${smtpServer}">${smtpServer}</span></li>
            <li class="tone-value"><span class="dot" aria-hidden="true"></span><span class="feature-label">Protocol</span><span class="feature-value" title="${smtpProtocol}">${smtpProtocol}</span></li>
            <li class="tone-${smtpAuthentication?then('on','off')}"><span class="dot" aria-hidden="true"></span><span class="feature-label">Authentication</span><span class="feature-value">${smtpAuthentication?then('On','Off')}</span></li>
            <li class="tone-value"><span class="dot" aria-hidden="true"></span><span class="feature-label">From</span><span class="feature-value" title="${smtpFrom}">${smtpFrom}</span></li>
        </ul>
    </article>
</section>
<section>
    <h2 class="section-title">Test mail</h2>
    <form method="post" action="/@admin/smtp/test" class="smtp-test">
        <@csrfform/>
        <label for="smtp-recipient">Recipient</label>
        <div class="smtp-test-row">
            <input type="email" id="smtp-recipient" name="recipient" autocomplete="off" spellcheck="false" maxlength="254" required placeholder="name@example.com">
            <button type="submit">Send</button>
        </div>
    </form>
    <p class="section-note">Sends one plain-text message from the configured <code>smtp.from</code> address and waits until the SMTP server accepts it or the connection times out.</p>
</section>
</@layout.page>
