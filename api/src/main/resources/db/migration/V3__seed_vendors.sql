-- Starting list of vendors. A starting point only: the owner can change it, and Stage 2 picks the
-- first monitored vendors separately. Whether each publishes a public OpenAPI spec is NOT verified.
insert into vendors (slug, name) values
    ('stripe',    'Stripe'),
    ('github',    'GitHub'),
    ('twilio',    'Twilio'),
    ('sendgrid',  'SendGrid'),
    ('slack',     'Slack'),
    ('shopify',   'Shopify'),
    ('openai',    'OpenAI'),
    ('anthropic', 'Anthropic');
