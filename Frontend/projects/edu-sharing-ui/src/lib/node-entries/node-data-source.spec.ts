import { Node } from 'ngx-edu-sharing-api';
import { ItemsCap } from './items-cap';
import { NodeDataSource } from './node-data-source';

describe('NodeDataSource', () => {
    const nodes = [1, 2, 3, 4, 5].map((id) => ({ ref: { id: String(id) } } as Node));

    function setup() {
        const dataSource = new NodeDataSource<Node>(nodes);
        const itemsCap = new ItemsCap<Node>();
        itemsCap.cap = 2;
        dataSource.itemsCap = itemsCap;
        const emissions: Node[][] = [];
        dataSource.connect().subscribe((data) => emissions.push(data));
        return { dataSource, itemsCap, emissions };
    }

    it('caps the rendered data', () => {
        const { emissions } = setup();
        expect(emissions.length).toBe(1);
        expect(emissions[0].length).toBe(2);
    });

    it('does not emit again when the same items cap is assigned', () => {
        const { dataSource, itemsCap, emissions } = setup();
        dataSource.itemsCap = itemsCap;
        dataSource.itemsCap = itemsCap;
        expect(emissions.length).toBe(1);
    });

    it('follows changes of the cap without reassigning it', () => {
        const { itemsCap, emissions } = setup();
        itemsCap.cap = 3;
        expect(emissions.length).toBe(2);
        expect(emissions[1].length).toBe(3);
    });

    it('reconnects when a different items cap is assigned', () => {
        const { dataSource, emissions } = setup();
        dataSource.itemsCap = new ItemsCap<Node>();
        expect(emissions[emissions.length - 1].length).toBe(5);
    });
});
