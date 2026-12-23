# Temporary product identity

Original vector marks: a folded blue map with a location-pin cutout. The mobile
variant adds a navigation arrow. Colour: #1976B9 with white details. SVG files
are reusable platform assets; Android VectorDrawables mirror the same geometry.

Use mobile for the launcher and landing page; platform for generic project icons
and missing deployment branding. Connected deployments keep the logo supplied by
their manifest. These marks do not incorporate QGIS or Geografica artwork.

## Web platform header branding

Mobile uses the connected platform's existing web header wordmark and display
label when its Vue bundle exposes static `brand-logo` and `brand-product` values.
It reads bounded same-origin assets without executing JavaScript or sending
account tokens. If that header format is unavailable, the manifest's platform
name and square icon remain the fallback. No web platform changes are required.
