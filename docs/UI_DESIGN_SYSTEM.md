# LeadsRelay UI design system

## Foundation

Adapted from [CodedThemes Mantis Free Angular v5.3.0](https://github.com/codedthemes/mantis-free-angular-admin-template/tree/v5.3.0), commit 23ed15fed953ea9176facf1b8e366b7bb4d465af. The admin container, sidebar, header, breadcrumb, authentication wrapper, dashboard grid, card and table styling follow the free template. The product uses its own mark and navigation. The app ships local Inter WOFF2 and the template's Tabler 1.41.1 outline webfont with only the required CSS selectors. See `frontend/public/licenses` for the CodedThemes, Inter, Tabler and Bootstrap notices.

The SCSS entry point is `frontend/src/styles.scss`. The existing Angular builder compiles selected Bootstrap 5.3.8 Sass components, utilities and Mantis-derived overrides. Bootstrap 5 still uses legacy Sass imports. The build silences those upstream Sass deprecation categories. Popper 2.11.8 satisfies Bootstrap's npm peer dependency. Neither Bootstrap JavaScript nor Popper is imported into the UI. There is no hosted font request, separate template application, demo authentication or paid component dependency.

## Public marketing layout

Keep the public header, drawer, footer, motion, typography and focus treatments under `.lr-site` or in encapsulated marketing components. Use the existing brand mark, Inter and Tabler. The content width tops out at 1320px. Use #1677FF for the large hero accent, #1165D6 for actions, #101828 for headings and #F5F8FF for alternating sections. Preserve visible focus, semantic disclosure elements, native dialogs and reduced-motion behaviour. Use the DOM preview and local illustrations with fictional data. Keep wide comparison tables scrollable within a labelled, focusable region. The shared Sass build omits unused Bootstrap dropdown and pagination styles. No Bootstrap JavaScript or separate UI library is required.

## Tokens and patterns

| Area | Implementation |
| --- | --- |
| Palette | `scss/settings/_colors.scss` preserves Mantis preset blues and greys. `scss/_theme.scss` defines semantic light/dark CSS variables |
| Color | Accent #1677ff, readable blue text #095fc7, action fill #1165d6, body #262626, muted #595959, white cards over #f5f5f5. Use semantic variables for dark mode |
| Type | Inter 400–700, 14 px base, 22 px page title, 12–13 px metadata. Avoid heading-only text as a button |
| Layout | Fixed 60 px header, 242 px sidebar, 64 px icon rail, mobile dialog below 992 px. Use the page heading and toolbar patterns with wrapping controls |
| Cards and tables | Subtle borders, 20 px default body padding, smaller phone spacing. Keep horizontal scrolling local to wide tables and the pipeline |
| Status | Shared status badge renders text alongside color. Use alerts with role alert for blocking errors and role status for asynchronous feedback |
| Forms | Visible labels, standard form-control and form-select, keyboard focus outlines, native calendar controls and submit locks. Use named search results for business entities |
| Modal interactions | WorkDialogComponent uses native showModal, Escape, focus containment and close. The mobile drawer uses the same platform behavior. Preserve dirty mapping confirmation |
| Data states | Skeleton while loading, actionable errors with retry for reads, explicit empty states. Avoid automatic mutation retries |
| Preferences | DisplayService writes only leadsrelay.dark and leadsrelay.collapsed. The root data-bs-theme attribute drives Bootstrap and custom tokens. Storage failures fall back to memory. Reduced motion disables transitions and animations |

Use `shared/components/ui.ts` for the brand, avatar, human-readable labels and badges. Use `shared/components/work-dialog.component` for focused editing, selection and confirmation. Add new outline selectors from the matching Mantis Tabler CSS when introducing a new glyph. See [architecture](FRONTEND_ARCHITECTURE.md) for route and permission conventions.
