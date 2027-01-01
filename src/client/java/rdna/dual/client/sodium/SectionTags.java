package rdna.dual.client.sodium;

/** Remembers which chunk section each draw of a Sodium batch belongs to. */
public interface SectionTags {
	byte[] dualrdna$sections();
}
