# Facebook Instant Form mapping

A workspace administrator configures each form separately under Integrations → Facebook Lead Ads. Synchronise the Page first, choose the form and open its mapping editor. Switching Pages or workspaces selects a different configuration, even when question labels match.

Form mappings and the [workspace field editor](WORKSPACE_CONFIGURATION.md#lead-fields) share the same field IDs. A renamed label keeps its mapping. Resolve active dependencies before archiving a field. A missing workspace business requirement flags the captured lead for review and can block a later transition. Provider identity and form mapping errors retain their existing review flow. [Automatic routing](AUTOMATIC_ROUTING.md) evaluates a new opportunity after field mapping and attribution.

## Configure a form

1. Check the discovered question identifiers, labels, types and choices. Suggestions use the provider key or standard question type. Translated labels can change.
2. Map at least one email or phone question. Select an active workspace service as the default, or map a service question. Map every mandatory question to a destination. You can ignore optional questions explicitly.
3. Choose each destination once. The first name and last name destinations can combine into a full name. For a custom destination, create a workspace lead field with a type and, for a picklist, its permitted options.
4. Select a transformation and optional default. For choices, associate the external option with an internal option or active service. Provider answers and manually corrected answers are validated by the same rules.
5. Validate, preview with synthetic answers, and save a draft to continue later. Activation immediately selects a new immutable revision for subsequent ingestion. Enable the form to accept submissions.
6. If the provider changes the question snapshot, check the mapping against the refreshed form and activate a new revision. Use the review queue to reprocess unresolved submissions.

## Destinations and conversions

| Provider key example | Destination | Conversion |
| --- | --- | --- |
| `full_name`, `first_name`, `last_name` | Contact name fields | Trim whitespace. Combine first and last when full name is absent. |
| `email`, `phone_number` | Contact email, phone | Validate and normalise the email. Convert phone input to international format. |
| `company_name`, `job_title`, `city`, `state`, `country`, `postal_code` | Contact company, job title and address fields | Trim text and enforce the destination length. Existing matched contacts retain their recorded details. |
| `customer_message` | Lead enquiry | Preserve text up to 10,000 characters. |
| `service_required` | Lead service | Resolve a configured active service by ID or exact name, ignoring case for names. |
| `estimated_budget` | Lead budget | Store a decimal amount with up to 15 integer digits and four fractional digits. |
| Custom question | Workspace custom lead field | Convert to the field's declared type. Each definition has a stable identifier. |

Custom fields support short and long text, whole numbers, decimals, currency amounts, ISO dates, booleans, single-select, multi-select, email and phone. Currency amounts preserve decimal precision. The form configuration carries no implicit currency conversion. Boolean input accepts yes/no, true/false and 1/0, ignoring letter case. Dates must be valid calendar dates in YYYY-MM-DD format. Number input uses decimal notation, without grouping separators.

International phone input can begin with `+` or `00`. For national numbers, configure the form's international calling code and, where applicable, the removable national trunk prefix. For example, calling code `+27` and prefix `0` convert `082 555 0101` to `+27825550101`. Leave the prefix empty where leading zeroes belong to the national number.

A scalar destination accepts one value. A multi-select destination stores every selected value as a JSON array. Unrecognised choices, multiple answers for a scalar, missing mandatory values and conversion errors require review. A rule's default applies when its source has no nonblank answers. Contact email and phone require a submitted value or an explicit reviewer correction because those fields identify a person.

## Example configuration

For a form with email, service and preferred appointment days, create a multi-select lead field named “Preferred days” with options “Weekdays” and “Weekends”. Select the workspace's existing services in the editor. The following illustrates the JSON representation. Replace `<field-id>` with the identifier returned when creating the custom field and use a service that exists in the workspace.

```json
{
  "rules": [
    {"source":"email","destination":"contact.email","required":true,"transform":"EMAIL"},
    {"source":"service_required","destination":"lead.service","required":true,"transform":"CHOICE","choices":{"consult":"Consultation"}},
    {"source":"preferred_days","destination":"custom.<field-id>","required":false,"transform":"CHOICE","choices":{"weekday":"Weekdays","weekend":"Weekends"}}
  ],
  "defaultServiceId": null,
  "phoneCountryCode": null,
  "phoneTrunkPrefix": null,
  "basedOnVersion": 0
}
```

Previewing an email of ` SAMPLE@example.test `, a service of `consult`, and two day selections produces `sample@example.test`, the workspace's Consultation service identifier, and `["Weekdays","Weekends"]`. The preview uses the same conversion code as the worker and creates no records.

## Revisions and reconciliation

Saving a draft records its author, timestamp, configuration and question snapshot. Activation creates another revision and updates the form's active revision. A stale editor with a prior revision receives HTTP 409 and must reload before saving. The history view identifies the current active revision and earlier saves.

Each processed submission records the revision that produced its mapped values. A later mapping change takes effect on the next submission or on explicit replay of an unresolved item with retained answers. Completed leads retain their original mapped fields. A submission with no usable contact method or unresolved service needs an authorised correction before lead creation.

## Mapping API

All paths are relative to `/api/workspaces/{workspaceId}` and require an active workspace administrator session.

| Method and suffix | Result |
| --- | --- |
| GET `/integrations/facebook/forms/{id}/mapping` | Latest editor configuration, active revision ID, suggestions, questions, destinations, available services and recent history |
| PUT `/integrations/facebook/forms/{id}/mapping` | Save a bounded draft |
| POST `/integrations/facebook/forms/{id}/mapping/validate` | Validate a configuration and return field-specific errors |
| POST `/integrations/facebook/forms/{id}/mapping/preview` | Evaluate `{configuration, answers}`; each answer key maps to an array of strings |
| POST `/integrations/facebook/forms/{id}/mapping/activate` | Validate and activate a new revision |
| GET `/integrations/facebook/forms/{id}/mapping/history?page=0&size=25` | Page through revision history in descending order |
| GET `/integrations/facebook/forms/{id}/mapping/history/{revisionId}` | Retrieve the saved configuration |
| GET or POST `/custom-fields` | List active lead fields or create a definition with `label`, `type` and `options` |
