// Prints what the generated api code depends on besides the specs: the generator versions and
// the generate-api scripts. Recorded after a successful generation (generate-api:record-spec)
// and compared by check-if-up-to-date, so a generator change regenerates the code.
const { scripts } = require('./package.json');

const fingerprint = {
    versions: Object.fromEntries(
        ['ng-openapi-gen', 'prettier'].map((name) => [
            name,
            require(`${name}/package.json`).version,
        ]),
    ),
    scripts: Object.fromEntries(
        Object.entries(scripts).filter(
            ([name]) => name.startsWith('generate-api:') && name !== 'generate-api:record-spec',
        ),
    ),
};
process.stdout.write(JSON.stringify(fingerprint, null, 2) + '\n');
